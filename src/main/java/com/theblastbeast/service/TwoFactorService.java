package com.theblastbeast.service;

import com.theblastbeast.domain.entity.User;
import com.theblastbeast.domain.entity.UserRecoveryCode;
import com.theblastbeast.domain.vo.TwoFactorRecoveryCodesResponse;
import com.theblastbeast.domain.vo.TwoFactorSetupResponse;
import com.theblastbeast.domain.vo.TwoFactorStatus;
import com.theblastbeast.exception.BusinessException;
import com.theblastbeast.exception.ErrorCode;
import com.theblastbeast.properties.TwoFactorProperties;
import com.theblastbeast.repository.UserRecoveryCodeRepository;
import com.theblastbeast.repository.UserRepository;
import com.theblastbeast.security.QrCodeGenerator;
import com.theblastbeast.security.TotpGenerator;
import com.theblastbeast.security.TwoFactorCrypto;
import com.theblastbeast.security.UserPrincipal;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Autenticación en dos pasos (TOTP estándar RFC 6238) para la redacción.
 * Los secretos se guardan cifrados con AES-256-GCM y los códigos de
 * recuperación como hash HMAC-SHA256 de un solo uso.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TwoFactorService {

    private static final String ISSUER = "The Blast Beast";
    private static final String RECOVERY_ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789";
    private static final int RECOVERY_GROUP_LENGTH = 5;
    private static final int RECOVERY_GROUPS = 2;
    private static final int RECOVERY_CODE_LENGTH = RECOVERY_GROUP_LENGTH * RECOVERY_GROUPS;

    private final UserRepository userRepository;
    private final UserRecoveryCodeRepository recoveryCodeRepository;
    private final PasswordEncoder passwordEncoder;
    private final TwoFactorCrypto crypto;
    private final TotpGenerator totpGenerator;
    private final QrCodeGenerator qrCodeGenerator;
    private final AuditService auditService;
    private final TwoFactorProperties properties;
    private final Clock clock;
    private final SecureRandom secureRandom = new SecureRandom();

    @Transactional(readOnly = true)
    public TwoFactorStatus status(UserPrincipal principal) {
        User user = loadActive(principal.id());
        boolean enabled = user.isTotpEnabled();
        TwoFactorStatus status = new TwoFactorStatus();
        status.setEnabled(enabled);
        status.setPendingSetup(!enabled && user.getTotpSecret() != null);
        status.setRecoveryCodesRemaining(enabled
                ? Math.toIntExact(recoveryCodeRepository.countByUserIdAndUsedAtIsNull(user.getId()))
                : 0);
        return status;
    }

    @Transactional
    public TwoFactorSetupResponse setup(UserPrincipal principal, String password) {
        log.debug("INIT - TwoFactorService -> setup() - user={}", principal.id());
        User user = loadActive(principal.id());
        if (user.isTotpEnabled()) {
            throw new BusinessException(ErrorCode.TWO_FACTOR_ALREADY_ENABLED);
        }
        requirePassword(user, password);

        String secret = totpGenerator.generateSecret();
        user.setTotpSecret(crypto.encrypt(secret));
        user.setTotpEnabled(false);
        user.setTotpLastUsedStep(null);
        userRepository.save(user);
        recoveryCodeRepository.deleteAllByUserId(user.getId());

        String uri = otpauthUri(user.getEmail(), secret);
        TwoFactorSetupResponse response = new TwoFactorSetupResponse();
        response.setSecret(secret);
        response.setOtpauthUri(uri);
        response.setQrDataUrl(qrCodeGenerator.toPngDataUrl(uri));
        log.info("END - TwoFactorService -> setup() - user={}, pendiente de verificar", user.getId());
        return response;
    }

    @Transactional
    public TwoFactorRecoveryCodesResponse enable(UserPrincipal principal, String code) {
        log.debug("INIT - TwoFactorService -> enable() - user={}", principal.id());
        User user = loadActive(principal.id());
        if (user.isTotpEnabled()) {
            throw new BusinessException(ErrorCode.TWO_FACTOR_ALREADY_ENABLED);
        }
        if (user.getTotpSecret() == null) {
            throw new BusinessException(ErrorCode.TWO_FACTOR_SETUP_NOT_STARTED);
        }
        String secret = crypto.decrypt(user.getTotpSecret());
        long step = totpGenerator.findMatchingStep(secret, stripSeparators(code), clock.instant())
                .orElseThrow(() -> new BusinessException(ErrorCode.TWO_FACTOR_CODE_INVALID));
        if (user.getTotpLastUsedStep() != null && step <= user.getTotpLastUsedStep()) {
            throw new BusinessException(ErrorCode.TWO_FACTOR_CODE_INVALID);
        }

        user.setTotpEnabled(true);
        user.setTotpLastUsedStep(step);
        userRepository.save(user);
        recoveryCodeRepository.deleteAllByUserId(user.getId());
        TwoFactorRecoveryCodesResponse response = issueRecoveryCodes(user);
        auditService.recordCurrent("two-factor.enable", "user", user.getId(),
                "Autenticación en dos pasos activada");
        log.info("END - TwoFactorService -> enable() - user={}", user.getId());
        return response;
    }

    @Transactional
    public void disable(UserPrincipal principal, String password, String code) {
        log.debug("INIT - TwoFactorService -> disable() - user={}", principal.id());
        User user = loadActive(principal.id());
        if (!user.isTotpEnabled()) {
            throw new BusinessException(ErrorCode.TWO_FACTOR_NOT_ENABLED);
        }
        requirePassword(user, password);
        verifySecondFactor(user, code);
        clear(user);
        userRepository.save(user);
        auditService.recordCurrent("two-factor.disable", "user", user.getId(),
                "Autenticación en dos pasos desactivada");
        log.info("END - TwoFactorService -> disable() - user={}", user.getId());
    }

    @Transactional
    public TwoFactorRecoveryCodesResponse regenerateRecoveryCodes(UserPrincipal principal,
            String password, String code) {
        log.debug("INIT - TwoFactorService -> regenerateRecoveryCodes() - user={}", principal.id());
        User user = loadActive(principal.id());
        if (!user.isTotpEnabled()) {
            throw new BusinessException(ErrorCode.TWO_FACTOR_NOT_ENABLED);
        }
        requirePassword(user, password);
        verifySecondFactor(user, code);
        recoveryCodeRepository.deleteAllByUserId(user.getId());
        TwoFactorRecoveryCodesResponse response = issueRecoveryCodes(user);
        auditService.recordCurrent("two-factor.recovery_codes", "user", user.getId(),
                "Códigos de recuperación de 2FA regenerados");
        log.info("END - TwoFactorService -> regenerateRecoveryCodes() - user={}", user.getId());
        return response;
    }

    /**
     * Verifica un código TOTP o de recuperación durante el login. Un código
     * TOTP no puede reutilizarse (se guarda el paso más alto consumido) y un
     * código de recuperación queda marcado como usado.
     */
    @Transactional
    public void verifyForLogin(User user, String code) {
        if (!user.isTotpEnabled() || user.getTotpSecret() == null) {
            throw new BusinessException(ErrorCode.TWO_FACTOR_CODE_INVALID);
        }
        verifySecondFactor(user, code);
        userRepository.save(user);
        log.debug("END - TwoFactorService -> verifyForLogin() - user={}", user.getId());
    }

    /**
     * Limpia la configuración de 2FA y los códigos de recuperación del usuario.
     * No abre transacción propia: los llamadores ya están en una transacción y
     * deben guardar el usuario después.
     */
    public void clear(User user) {
        user.setTotpSecret(null);
        user.setTotpEnabled(false);
        user.setTotpLastUsedStep(null);
        if (user.getId() != null) {
            recoveryCodeRepository.deleteAllByUserId(user.getId());
        }
    }

    private void verifySecondFactor(User user, String code) {
        if (isTotpFormat(code)) {
            String secret = crypto.decrypt(user.getTotpSecret());
            long step = totpGenerator.findMatchingStep(secret, stripSeparators(code), clock.instant())
                    .orElseThrow(() -> new BusinessException(ErrorCode.TWO_FACTOR_CODE_INVALID));
            if (user.getTotpLastUsedStep() != null && step <= user.getTotpLastUsedStep()) {
                throw new BusinessException(ErrorCode.TWO_FACTOR_CODE_INVALID);
            }
            user.setTotpLastUsedStep(step);
            return;
        }

        String normalized = TwoFactorCrypto.normalizeRecoveryCode(code);
        if (normalized.isEmpty()) {
            throw new BusinessException(ErrorCode.TWO_FACTOR_CODE_INVALID);
        }
        String hash = crypto.hashRecoveryCode(normalized);
        UserRecoveryCode recoveryCode = recoveryCodeRepository
                .findByUserIdAndCodeHashAndUsedAtIsNull(user.getId(), hash)
                .orElseThrow(() -> new BusinessException(ErrorCode.TWO_FACTOR_CODE_INVALID));
        recoveryCode.setUsedAt(OffsetDateTime.now(clock));
        recoveryCodeRepository.save(recoveryCode);
    }

    private TwoFactorRecoveryCodesResponse issueRecoveryCodes(User user) {
        int count = properties.recoveryCodeCount();
        Set<String> codes = new LinkedHashSet<>();
        while (codes.size() < count) {
            codes.add(newRecoveryCode());
        }
        List<UserRecoveryCode> entities = new ArrayList<>(codes.size());
        for (String code : codes) {
            UserRecoveryCode entity = new UserRecoveryCode();
            entity.setUser(user);
            entity.setCodeHash(crypto.hashRecoveryCode(code));
            entities.add(entity);
        }
        recoveryCodeRepository.saveAll(entities);

        TwoFactorRecoveryCodesResponse response = new TwoFactorRecoveryCodesResponse();
        response.setRecoveryCodes(new ArrayList<>(codes));
        response.setRemaining(codes.size());
        return response;
    }

    private String newRecoveryCode() {
        StringBuilder raw = new StringBuilder(RECOVERY_CODE_LENGTH);
        for (int index = 0; index < RECOVERY_CODE_LENGTH; index++) {
            raw.append(RECOVERY_ALPHABET.charAt(secureRandom.nextInt(RECOVERY_ALPHABET.length())));
        }
        return raw.substring(0, RECOVERY_GROUP_LENGTH)
                + "-"
                + raw.substring(RECOVERY_GROUP_LENGTH);
    }

    private String otpauthUri(String email, String secret) {
        String issuer = urlEncode(ISSUER);
        String label = issuer + ":" + urlEncode(email);
        return "otpauth://totp/" + label
                + "?secret=" + secret
                + "&issuer=" + issuer
                + "&algorithm=SHA1"
                + "&digits=" + TotpGenerator.DIGITS
                + "&period=" + TotpGenerator.PERIOD_SECONDS;
    }

    private String urlEncode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private void requirePassword(User user, String password) {
        if (password == null || !passwordEncoder.matches(password, user.getPasswordHash())) {
            throw new BusinessException(ErrorCode.CURRENT_PASSWORD_INVALID);
        }
    }

    private User loadActive(Long userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new BusinessException(ErrorCode.AUTH_REQUIRED));
        if (!user.isActive()) {
            throw new BusinessException(ErrorCode.USER_DISABLED);
        }
        return user;
    }

    private static boolean isTotpFormat(String code) {
        return code != null && stripSeparators(code).matches("\\d{" + TotpGenerator.DIGITS + "}");
    }

    private static String stripSeparators(String code) {
        return code == null ? "" : code.replaceAll("[\\s-]", "");
    }
}
