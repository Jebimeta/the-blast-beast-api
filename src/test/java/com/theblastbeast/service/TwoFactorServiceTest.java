package com.theblastbeast.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.theblastbeast.domain.entity.Role;
import com.theblastbeast.domain.entity.User;
import com.theblastbeast.domain.entity.UserRecoveryCode;
import com.theblastbeast.domain.entity.UserStatus;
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
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;

@ExtendWith(MockitoExtension.class)
@DisplayName("TwoFactorService")
class TwoFactorServiceTest {

    private static final TwoFactorProperties PROPERTIES = new TwoFactorProperties(
            "clave-de-pruebas-para-dos-factores-32-caracteres", Duration.ofMinutes(5), 10);
    private static final String RAW_SECRET = "JBSWY3DPEHPK3PXPJBSWY3DPEHPK3PXP";

    @Mock
    private UserRepository userRepository;

    @Mock
    private UserRecoveryCodeRepository recoveryCodeRepository;

    @Mock
    private PasswordEncoder passwordEncoder;

    @Mock
    private AuditService auditService;

    private FixedClock clock;
    private TwoFactorCrypto crypto;
    private TotpGenerator totpGenerator;
    private TwoFactorService service;
    private User user;
    private UserPrincipal principal;

    @BeforeEach
    void setUp() {
        clock = new FixedClock(Instant.parse("2026-12-25T12:00:00Z"));
        crypto = new TwoFactorCrypto(PROPERTIES);
        totpGenerator = new TotpGenerator();
        service = new TwoFactorService(userRepository, recoveryCodeRepository, passwordEncoder,
                crypto, totpGenerator, new QrCodeGenerator(), auditService, PROPERTIES, clock);

        user = new User();
        user.setId(7L);
        user.setEmail("redaccion@theblastbeast.com");
        user.setDisplayName("Redacción");
        user.setPasswordHash("hash");
        user.setRole(Role.ADMIN);
        user.setStatus(UserStatus.ACTIVE);
        principal = new UserPrincipal(user.getId(), user.getEmail(), user.getDisplayName(), user.getRole());
    }

    @Test
    @DisplayName("status refleja pendiente, activado y códigos restantes")
    void status() {
        when(userRepository.findById(7L)).thenReturn(Optional.of(user));

        TwoFactorStatus initial = service.status(principal);
        assertThat(initial.getEnabled()).isFalse();
        assertThat(initial.getPendingSetup()).isFalse();
        assertThat(initial.getRecoveryCodesRemaining()).isZero();

        user.setTotpSecret(crypto.encrypt(RAW_SECRET));
        TwoFactorStatus pending = service.status(principal);
        assertThat(pending.getEnabled()).isFalse();
        assertThat(pending.getPendingSetup()).isTrue();
        assertThat(pending.getRecoveryCodesRemaining()).isZero();

        user.setTotpEnabled(true);
        when(recoveryCodeRepository.countByUserIdAndUsedAtIsNull(7L)).thenReturn(7L);
        TwoFactorStatus enabled = service.status(principal);
        assertThat(enabled.getEnabled()).isTrue();
        assertThat(enabled.getPendingSetup()).isFalse();
        assertThat(enabled.getRecoveryCodesRemaining()).isEqualTo(7);
    }

    @Test
    @DisplayName("status rechaza usuarios desactivados")
    void statusUsuarioDesactivado() {
        user.setStatus(UserStatus.DISABLED);
        when(userRepository.findById(7L)).thenReturn(Optional.of(user));

        assertThatThrownBy(() -> service.status(principal))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.USER_DISABLED));
    }

    @Test
    @DisplayName("setup guarda el secreto cifrado y devuelve clave manual, URI y QR")
    void setupCorrecto() {
        when(userRepository.findById(7L)).thenReturn(Optional.of(user));
        when(passwordEncoder.matches("actual", "hash")).thenReturn(true);

        TwoFactorSetupResponse response = service.setup(principal, "actual");

        assertThat(response.getSecret()).matches("[A-Z2-7]{32}");
        assertThat(response.getOtpauthUri())
                .startsWith("otpauth://totp/The%20Blast%20Beast:redaccion%40theblastbeast.com?secret="
                        + response.getSecret())
                .endsWith("&issuer=The%20Blast%20Beast&algorithm=SHA1&digits=6&period=30");
        assertThat(response.getQrDataUrl()).startsWith("data:image/png;base64,");
        assertThat(user.isTotpEnabled()).isFalse();
        assertThat(user.getTotpSecret()).isNotBlank().isNotEqualTo(response.getSecret());
        assertThat(crypto.decrypt(user.getTotpSecret())).isEqualTo(response.getSecret());
        verify(userRepository).save(user);
        verify(recoveryCodeRepository).deleteAllByUserId(7L);
        verify(auditService, never()).recordCurrent(any(), any(), any(), any());
    }

    @Test
    @DisplayName("setup rechaza contraseña incorrecta y 2FA ya activado")
    void setupRechazos() {
        when(userRepository.findById(7L)).thenReturn(Optional.of(user));
        when(passwordEncoder.matches("mala", "hash")).thenReturn(false);

        assertThatThrownBy(() -> service.setup(principal, "mala"))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.CURRENT_PASSWORD_INVALID));
        verify(userRepository, never()).save(any());

        user.setTotpEnabled(true);
        assertThatThrownBy(() -> service.setup(principal, "actual"))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.TWO_FACTOR_ALREADY_ENABLED));
    }

    @Test
    @DisplayName("enable exige setup previo y rechaza códigos incorrectos")
    void enableValidaciones() {
        when(userRepository.findById(7L)).thenReturn(Optional.of(user));

        assertThatThrownBy(() -> service.enable(principal, "123456"))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.TWO_FACTOR_SETUP_NOT_STARTED));

        user.setTotpSecret(crypto.encrypt(RAW_SECRET));
        assertThatThrownBy(() -> service.enable(principal, "000000"))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.TWO_FACTOR_CODE_INVALID));
        assertThat(user.isTotpEnabled()).isFalse();
        verify(recoveryCodeRepository, never()).saveAll(anyList());

        user.setTotpEnabled(true);
        assertThatThrownBy(() -> service.enable(principal, "123456"))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.TWO_FACTOR_ALREADY_ENABLED));
    }

    @Test
    @DisplayName("enable activa 2FA, guarda el paso consumido y entrega códigos de recuperación")
    void enableCorrecto() {
        user.setTotpSecret(crypto.encrypt(RAW_SECRET));
        when(userRepository.findById(7L)).thenReturn(Optional.of(user));
        long currentStep = totpGenerator.currentStep(clock.instant());
        String code = totpGenerator.generateCode(RAW_SECRET, currentStep - 1);
        String spacedCode = code.substring(0, 3) + " " + code.substring(3);

        TwoFactorRecoveryCodesResponse response = service.enable(principal, spacedCode);

        assertThat(user.isTotpEnabled()).isTrue();
        assertThat(user.getTotpLastUsedStep()).isEqualTo(currentStep - 1);
        assertThat(response.getRecoveryCodes()).hasSize(10)
                .allMatch(item -> item.matches("[A-HJ-KM-NP-Z2-9]{5}-[A-HJ-KM-NP-Z2-9]{5}"));
        assertThat(response.getRecoveryCodes()).doesNotHaveDuplicates();
        assertThat(response.getRemaining()).isEqualTo(10);
        verify(userRepository).save(user);
        verify(recoveryCodeRepository).deleteAllByUserId(7L);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<UserRecoveryCode>> captor = ArgumentCaptor.forClass(List.class);
        verify(recoveryCodeRepository).saveAll(captor.capture());
        List<UserRecoveryCode> saved = captor.getValue();
        assertThat(saved).hasSize(10);
        assertThat(saved).allSatisfy(entity -> {
            assertThat(entity.getUser()).isSameAs(user);
            assertThat(entity.getCodeHash()).hasSize(64).matches("[0-9a-f]{64}");
            assertThat(entity.getUsedAt()).isNull();
        });
        verify(auditService).recordCurrent(org.mockito.ArgumentMatchers.eq("two-factor.enable"),
                org.mockito.ArgumentMatchers.eq("user"), org.mockito.ArgumentMatchers.eq(7L), any());
    }

    @Test
    @DisplayName("verifyForLogin consume un TOTP y bloquea su reutilización")
    void verifyForLoginTotpAntiReplay() {
        user.setTotpSecret(crypto.encrypt(RAW_SECRET));
        user.setTotpEnabled(true);
        long step = totpGenerator.currentStep(clock.instant());
        String code = totpGenerator.generateCode(RAW_SECRET, step);

        service.verifyForLogin(user, code);

        assertThat(user.getTotpLastUsedStep()).isEqualTo(step);
        verify(userRepository).save(user);

        assertThatThrownBy(() -> service.verifyForLogin(user, code))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.TWO_FACTOR_CODE_INVALID));
    }

    @Test
    @DisplayName("verifyForLogin acepta el código del paso siguiente y rechaza el anterior tras consumirlo")
    void verifyForLoginVentana() {
        user.setTotpSecret(crypto.encrypt(RAW_SECRET));
        user.setTotpEnabled(true);
        long step = totpGenerator.currentStep(clock.instant());
        String next = totpGenerator.generateCode(RAW_SECRET, step + 1);

        service.verifyForLogin(user, next);

        assertThat(user.getTotpLastUsedStep()).isEqualTo(step + 1);
        String current = totpGenerator.generateCode(RAW_SECRET, step);
        assertThatThrownBy(() -> service.verifyForLogin(user, current))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    @DisplayName("verifyForLogin consume un código de recuperación una sola vez")
    void verifyForLoginCodigoRecuperacion() {
        user.setTotpSecret(crypto.encrypt(RAW_SECRET));
        user.setTotpEnabled(true);
        UserRecoveryCode stored = new UserRecoveryCode();
        stored.setUser(user);
        stored.setCodeHash(crypto.hashRecoveryCode("ABCDE-FGHJK"));
        when(recoveryCodeRepository.findByUserIdAndCodeHashAndUsedAtIsNull(
                7L, crypto.hashRecoveryCode("ABCDE-FGHJK"))).thenReturn(Optional.of(stored));

        service.verifyForLogin(user, "abcde fghjk");

        assertThat(stored.getUsedAt()).isNotNull();
        verify(recoveryCodeRepository).save(stored);
        verify(userRepository).save(user);
    }

    @Test
    @DisplayName("verifyForLogin rechaza códigos de recuperación desconocidos y usuarios sin 2FA")
    void verifyForLoginRechazos() {
        when(recoveryCodeRepository.findByUserIdAndCodeHashAndUsedAtIsNull(anyLong(), any()))
                .thenReturn(Optional.empty());
        user.setTotpEnabled(true);
        user.setTotpSecret(crypto.encrypt(RAW_SECRET));

        assertThatThrownBy(() -> service.verifyForLogin(user, "ABCDE-FGHJK"))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.TWO_FACTOR_CODE_INVALID));
        assertThatThrownBy(() -> service.verifyForLogin(user, " "))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.TWO_FACTOR_CODE_INVALID));

        user.setTotpEnabled(false);
        assertThatThrownBy(() -> service.verifyForLogin(user, "123456"))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.TWO_FACTOR_CODE_INVALID));
        verify(userRepository, never()).save(any());
    }

    @Test
    @DisplayName("disable exige contraseña y código, limpia todo y audita")
    void disableCorrecto() {
        user.setTotpSecret(crypto.encrypt(RAW_SECRET));
        user.setTotpEnabled(true);
        user.setTotpLastUsedStep(100L);
        when(userRepository.findById(7L)).thenReturn(Optional.of(user));
        when(passwordEncoder.matches("actual", "hash")).thenReturn(true);
        long step = totpGenerator.currentStep(clock.instant());
        String code = totpGenerator.generateCode(RAW_SECRET, step);

        service.disable(principal, "actual", code);

        assertThat(user.getTotpSecret()).isNull();
        assertThat(user.isTotpEnabled()).isFalse();
        assertThat(user.getTotpLastUsedStep()).isNull();
        verify(recoveryCodeRepository).deleteAllByUserId(7L);
        verify(userRepository).save(user);
        verify(auditService).recordCurrent(org.mockito.ArgumentMatchers.eq("two-factor.disable"),
                org.mockito.ArgumentMatchers.eq("user"), org.mockito.ArgumentMatchers.eq(7L), any());
    }

    @Test
    @DisplayName("disable valida estado, contraseña y código")
    void disableRechazos() {
        when(userRepository.findById(7L)).thenReturn(Optional.of(user));
        assertThatThrownBy(() -> service.disable(principal, "actual", "123456"))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.TWO_FACTOR_NOT_ENABLED));

        user.setTotpEnabled(true);
        user.setTotpSecret(crypto.encrypt(RAW_SECRET));
        assertThatThrownBy(() -> service.disable(principal, "mala", "123456"))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.CURRENT_PASSWORD_INVALID));

        when(passwordEncoder.matches("actual", "hash")).thenReturn(true);
        assertThatThrownBy(() -> service.disable(principal, "actual", "000000"))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.TWO_FACTOR_CODE_INVALID));
        assertThat(user.isTotpEnabled()).isTrue();
        verify(userRepository, never()).save(any());
    }

    @Test
    @DisplayName("regenerateRecoveryCodes valida y sustituye los códigos anterioriores")
    void regeneraCodigos() {
        user.setTotpEnabled(true);
        user.setTotpSecret(crypto.encrypt(RAW_SECRET));
        when(userRepository.findById(7L)).thenReturn(Optional.of(user));
        when(passwordEncoder.matches("actual", "hash")).thenReturn(true);
        long step = totpGenerator.currentStep(clock.instant());
        String code = totpGenerator.generateCode(RAW_SECRET, step);

        TwoFactorRecoveryCodesResponse response = service.regenerateRecoveryCodes(principal, "actual", code);

        assertThat(response.getRecoveryCodes()).hasSize(10);
        assertThat(response.getRemaining()).isEqualTo(10);
        verify(recoveryCodeRepository).deleteAllByUserId(7L);
        verify(recoveryCodeRepository).saveAll(anyList());
        verify(auditService).recordCurrent(
                org.mockito.ArgumentMatchers.eq("two-factor.recovery_codes"),
                org.mockito.ArgumentMatchers.eq("user"), org.mockito.ArgumentMatchers.eq(7L), any());
    }

    @Test
    @DisplayName("regenerateRecoveryCodes exige 2FA activado")
    void regeneraRechazaSinDosFactores() {
        when(userRepository.findById(7L)).thenReturn(Optional.of(user));

        assertThatThrownBy(() -> service.regenerateRecoveryCodes(principal, "actual", "123456"))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.TWO_FACTOR_NOT_ENABLED));
        verify(recoveryCodeRepository, never()).deleteAllByUserId(any());
    }

    @Test
    @DisplayName("clear borra secreto, estado, paso y códigos de recuperación")
    void clear() {
        user.setTotpSecret("cifrado");
        user.setTotpEnabled(true);
        user.setTotpLastUsedStep(123L);

        service.clear(user);

        assertThat(user.getTotpSecret()).isNull();
        assertThat(user.isTotpEnabled()).isFalse();
        assertThat(user.getTotpLastUsedStep()).isNull();
        verify(recoveryCodeRepository).deleteAllByUserId(7L);
    }

    private static final class FixedClock extends Clock {

        private final Instant instant;

        private FixedClock(Instant instant) {
            this.instant = instant;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }
}
