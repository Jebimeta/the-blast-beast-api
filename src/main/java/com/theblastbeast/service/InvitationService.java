package com.theblastbeast.service;

import com.theblastbeast.domain.entity.Role;
import com.theblastbeast.domain.entity.User;
import com.theblastbeast.domain.entity.UserInvitation;
import com.theblastbeast.domain.entity.UserStatus;
import com.theblastbeast.domain.vo.AdminInvitation;
import com.theblastbeast.domain.vo.InvitationAcceptRequest;
import com.theblastbeast.domain.vo.InvitationCreateRequest;
import com.theblastbeast.domain.vo.InvitationCreatedResponse;
import com.theblastbeast.domain.vo.InvitationDelivery;
import com.theblastbeast.domain.vo.InvitationInfo;
import com.theblastbeast.exception.BusinessException;
import com.theblastbeast.exception.ErrorCode;
import com.theblastbeast.properties.InvitationProperties;
import com.theblastbeast.properties.SiteProperties;
import com.theblastbeast.repository.UserInvitationRepository;
import com.theblastbeast.repository.UserRepository;
import com.theblastbeast.security.CurrentUserProvider;
import com.theblastbeast.security.PasswordPolicy;
import com.theblastbeast.service.AuthenticationService.AuthSession;
import com.theblastbeast.util.TokenUtils;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Invitaciones para incorporar redactores sin que el administrador tenga que
 * elegir su contraseña. El administrador crea la invitación, el redactor
 * recibe un enlace temporal y elige su propia contraseña al aceptarla.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class InvitationService {

    private static final int TOKEN_BYTES = 32;

    private final UserInvitationRepository invitationRepository;
    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final AuthenticationService authenticationService;
    private final InvitationMailer invitationMailer;
    private final InvitationProperties invitationProperties;
    private final SiteProperties siteProperties;
    private final AuditService auditService;
    private final CurrentUserProvider currentUserProvider;
    private final TransactionTemplate transactionTemplate;

    @Transactional(readOnly = true)
    public List<AdminInvitation> list() {
        OffsetDateTime now = OffsetDateTime.now();
        return invitationRepository
                .findByAcceptedAtIsNullAndRevokedAtIsNullAndExpiresAtAfterOrderByCreatedAtDesc(now)
                .stream()
                .map(this::toAdminInvitation)
                .toList();
    }

    /**
     * La invitación se guarda y se confirma en su propia transacción antes de
     * hablar con el servidor SMTP: un correo lento o caído no debe mantener
     * abierta una conexión ni un bloqueo de base de datos. Si el envío falla,
     * la invitación ya creada se devuelve en modo manual con su enlace.
     */
    public InvitationCreatedResponse create(InvitationCreateRequest request) {
        log.debug("INIT - InvitationService -> create() - email={}", request.getEmail());
        String email = normalizeEmail(request.getEmail());
        String displayName = request.getDisplayName().trim();

        PendingInvitation pending = Objects.requireNonNull(
                transactionTemplate.execute(status -> persistInvitation(email, displayName)),
                "No se pudo crear la invitación");

        String url = invitationUrl(pending.rawToken());
        boolean sent = invitationMailer.sendInvitation(
                email, displayName, url, pending.invitation().getExpiresAt());
        InvitationCreatedResponse response = new InvitationCreatedResponse();
        response.setInvitation(pending.view());
        if (sent) {
            response.setDelivery(InvitationDelivery.EMAIL);
        } else {
            response.setDelivery(InvitationDelivery.MANUAL);
            response.setInvitationUrl(url);
            log.info("Invitación manual para {}: {}", email, url);
        }
        log.info("END - InvitationService -> create() - id={}, delivery={}",
                pending.invitation().getId(), response.getDelivery());
        return response;
    }

    private PendingInvitation persistInvitation(String email, String displayName) {
        if (userRepository.existsByEmailIgnoreCase(email)) {
            throw new BusinessException(ErrorCode.USER_EMAIL_ALREADY_EXISTS);
        }
        OffsetDateTime now = OffsetDateTime.now();
        List<UserInvitation> previous = invitationRepository
                .findByEmailIgnoreCaseAndAcceptedAtIsNullAndRevokedAtIsNull(email);
        for (UserInvitation pending : previous) {
            pending.setRevokedAt(now);
        }

        String rawToken = TokenUtils.generate(TOKEN_BYTES);
        User creator = userRepository.findById(currentUserProvider.id())
                .orElseThrow(() -> new BusinessException(ErrorCode.AUTH_REQUIRED));
        UserInvitation invitation = new UserInvitation();
        invitation.setEmail(email);
        invitation.setDisplayName(displayName);
        invitation.setTokenHash(TokenUtils.sha256Hex(rawToken));
        invitation.setExpiresAt(now.plus(invitationProperties.ttl()));
        invitation.setCreatedBy(creator);
        invitationRepository.saveAndFlush(invitation);
        auditService.recordCurrent("invitation.create", "invitation", invitation.getId(),
                "Invitación creada para " + email);
        return new PendingInvitation(invitation, rawToken, toAdminInvitation(invitation));
    }

    private record PendingInvitation(
            UserInvitation invitation, String rawToken, AdminInvitation view) {
    }

    @Transactional
    public void revoke(Long id) {
        log.debug("INIT - InvitationService -> revoke() - id={}", id);
        UserInvitation invitation = invitationRepository.findById(id)
                .orElseThrow(() -> new BusinessException(ErrorCode.INVITATION_NOT_FOUND));
        if (invitation.getAcceptedAt() != null) {
            throw new BusinessException(ErrorCode.INVITATION_ALREADY_ACCEPTED);
        }
        if (invitation.getRevokedAt() != null) {
            return;
        }
        invitation.setRevokedAt(OffsetDateTime.now());
        invitationRepository.save(invitation);
        auditService.recordCurrent("invitation.revoke", "invitation", invitation.getId(),
                "Invitación revocada para " + invitation.getEmail());
        log.info("END - InvitationService -> revoke() - id={}", id);
    }

    @Transactional(readOnly = true)
    public InvitationInfo info(String rawToken) {
        UserInvitation invitation = findUsable(rawToken, false);
        InvitationInfo info = new InvitationInfo();
        info.setEmail(invitation.getEmail());
        info.setDisplayName(invitation.getDisplayName());
        info.setExpiresAt(invitation.getExpiresAt());
        return info;
    }

    @Transactional
    public AuthSession accept(InvitationAcceptRequest request) {
        log.debug("INIT - InvitationService -> accept()");
        String password = request.getPassword();
        if (!PasswordPolicy.isAcceptable(password)) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR,
                    "La contraseña debe tener entre 12 y 200 caracteres");
        }
        UserInvitation invitation = findUsable(request.getToken(), true);
        if (userRepository.existsByEmailIgnoreCase(invitation.getEmail())) {
            throw new BusinessException(ErrorCode.INVITATION_CLOSED,
                    "Ya existe una cuenta con ese correo");
        }

        User user = new User();
        user.setEmail(invitation.getEmail());
        user.setDisplayName(invitation.getDisplayName());
        user.setPasswordHash(passwordEncoder.encode(password));
        user.setRole(Role.EDITOR);
        user.setStatus(UserStatus.ACTIVE);
        userRepository.saveAndFlush(user);

        invitation.setAcceptedAt(OffsetDateTime.now());
        invitationRepository.save(invitation);
        auditService.recordActor(user.getId(), user.getDisplayName(), "invitation.accept",
                "user", user.getId(), "Invitación aceptada por " + user.getEmail());
        AuthSession session = authenticationService.issueSession(user);
        log.info("END - InvitationService -> accept() - user={}", user.getId());
        return session;
    }

    private UserInvitation findUsable(String rawToken, boolean lock) {
        String hash = TokenUtils.sha256Hex(rawToken == null ? "" : rawToken);
        Optional<UserInvitation> found = lock
                ? invitationRepository.findByTokenHashForUpdate(hash)
                : invitationRepository.findByTokenHash(hash);
        UserInvitation invitation = found
                .orElseThrow(() -> new BusinessException(ErrorCode.INVITATION_NOT_FOUND));
        if (invitation.getAcceptedAt() != null) {
            throw new BusinessException(ErrorCode.INVITATION_ALREADY_ACCEPTED);
        }
        if (invitation.getRevokedAt() != null) {
            throw new BusinessException(ErrorCode.INVITATION_CLOSED);
        }
        if (!invitation.getExpiresAt().isAfter(OffsetDateTime.now())) {
            throw new BusinessException(ErrorCode.INVITATION_EXPIRED);
        }
        return invitation;
    }

    private String invitationUrl(String rawToken) {
        String base = siteProperties.baseUrl();
        if (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base + "/admin/invitar/" + rawToken;
    }

    private String normalizeEmail(String email) {
        return email.trim().toLowerCase(Locale.ROOT);
    }

    private AdminInvitation toAdminInvitation(UserInvitation invitation) {
        AdminInvitation response = new AdminInvitation();
        response.setId(invitation.getId());
        response.setEmail(invitation.getEmail());
        response.setDisplayName(invitation.getDisplayName());
        response.setExpiresAt(invitation.getExpiresAt());
        response.setCreatedAt(invitation.getCreatedAt());
        response.setCreatedByName(invitation.getCreatedBy().getDisplayName());
        return response;
    }
}
