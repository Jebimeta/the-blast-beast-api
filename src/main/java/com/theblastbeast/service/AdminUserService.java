package com.theblastbeast.service;

import com.theblastbeast.domain.entity.Role;
import com.theblastbeast.domain.entity.User;
import com.theblastbeast.domain.entity.UserStatus;
import com.theblastbeast.domain.vo.AdminRole;
import com.theblastbeast.domain.vo.AdminUser;
import com.theblastbeast.domain.vo.AdminUserPage;
import com.theblastbeast.domain.vo.AdminUserPasswordRequest;
import com.theblastbeast.domain.vo.AdminUserStatus;
import com.theblastbeast.domain.vo.AdminUserUpdateRequest;
import com.theblastbeast.exception.BusinessException;
import com.theblastbeast.exception.ErrorCode;
import com.theblastbeast.repository.ArticleRepository;
import com.theblastbeast.repository.ArticleRevisionRepository;
import com.theblastbeast.repository.RefreshTokenRepository;
import com.theblastbeast.repository.UserRepository;
import com.theblastbeast.security.CurrentUserProvider;
import com.theblastbeast.security.PasswordPolicy;
import jakarta.persistence.criteria.Predicate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

/**
 * Gestión de perfiles de redacción. Las altas se realizan mediante invitación
 * ({@link InvitationService}) y crean siempre redactores ({@code EDITOR}); el
 * rol de un perfil existente no se cambia por API.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AdminUserService {

    private static final int DEFAULT_PAGE_SIZE = 20;
    private static final int MAX_PAGE_SIZE = 50;

    private final UserRepository userRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final ArticleRepository articleRepository;
    private final ArticleRevisionRepository revisionRepository;
    private final PasswordEncoder passwordEncoder;
    private final CurrentUserProvider currentUserProvider;
    private final AuditService auditService;
    private final TwoFactorService twoFactorService;

    @Transactional(readOnly = true)
    public AdminUserPage list(Integer page, Integer size, String q, AdminRole role,
            AdminUserStatus status) {
        log.debug("INIT - AdminUserService -> list() - role={}, status={}, q={}", role, status, q);
        int safePage = page == null ? 0 : Math.max(page, 0);
        int safeSize = size == null
                ? DEFAULT_PAGE_SIZE
                : Math.min(Math.max(size, 1), MAX_PAGE_SIZE);

        Specification<User> specification = buildSpecification(q, role, status);
        Page<User> result = userRepository.findAll(specification,
                PageRequest.of(safePage, safeSize,
                        Sort.by("displayName").ascending().and(Sort.by("id").ascending())));

        AdminUserPage response = new AdminUserPage();
        response.setContent(result.getContent().stream().map(this::toAdminUser).toList());
        response.setPage(result.getNumber());
        response.setSize(result.getSize());
        response.setTotalElements(result.getTotalElements());
        response.setTotalPages(result.getTotalPages());
        response.setFirst(result.isFirst());
        response.setLast(result.isLast());
        log.debug("END - AdminUserService -> list() - {} perfiles", result.getNumberOfElements());
        return response;
    }

    @Transactional
    public AdminUser update(Long id, AdminUserUpdateRequest request) {
        log.debug("INIT - AdminUserService -> update() - id={}", id);
        User user = find(id);
        String email = normalizeEmail(request.getEmail());
        if (userRepository.existsByEmailIgnoreCaseAndIdNot(email, id)) {
            throw new BusinessException(ErrorCode.USER_EMAIL_ALREADY_EXISTS);
        }

        UserStatus targetStatus = UserStatus.valueOf(request.getStatus().name());
        boolean disabling = user.isActive() && targetStatus == UserStatus.DISABLED;
        if (disabling) {
            if (id.equals(currentUserProvider.id())) {
                throw new BusinessException(ErrorCode.USER_SELF_ACTION,
                        "No puedes desactivar tu propio perfil");
            }
            if (user.getRole() == Role.ADMIN
                    && userRepository.countByRoleAndStatus(Role.ADMIN, UserStatus.ACTIVE) <= 1) {
                throw new BusinessException(ErrorCode.USER_LAST_ADMIN);
            }
        }

        user.setDisplayName(request.getDisplayName().trim());
        user.setEmail(email);
        user.setStatus(targetStatus);
        userRepository.saveAndFlush(user);

        if (disabling) {
            refreshTokenRepository.revokeAllByUserId(id);
        }
        auditService.recordCurrent("user.update", "user", id,
                "Perfil actualizado: " + user.getDisplayName() + " (" + email + ", "
                        + targetStatus + ")");
        log.info("END - AdminUserService -> update() - id={}, status={}", id, targetStatus);
        return toAdminUser(user);
    }

    @Transactional
    public void resetPassword(Long id, AdminUserPasswordRequest request) {
        log.debug("INIT - AdminUserService -> resetPassword() - id={}", id);
        User user = find(id);
        requireAcceptablePassword(request.getPassword());

        user.setPasswordHash(passwordEncoder.encode(request.getPassword()));
        userRepository.saveAndFlush(user);
        int revoked = refreshTokenRepository.revokeAllByUserId(id);
        auditService.recordCurrent("user.password.reset", "user", id,
                "Contraseña restablecida para " + user.getEmail());
        log.info("END - AdminUserService -> resetPassword() - id={}, sesionesRevocadas={}", id, revoked);
    }

    @Transactional
    public void resetTwoFactor(Long id) {
        log.debug("INIT - AdminUserService -> resetTwoFactor() - id={}", id);
        User user = find(id);
        if (id.equals(currentUserProvider.id())) {
            throw new BusinessException(ErrorCode.USER_SELF_ACTION,
                    "No puedes restablecer tu propia verificación en dos pasos");
        }
        twoFactorService.clear(user);
        userRepository.saveAndFlush(user);
        auditService.recordCurrent("user.two-factor.reset", "user", id,
                "Verificación en dos pasos restablecida para " + user.getEmail());
        log.info("END - AdminUserService -> resetTwoFactor() - id={}", id);
    }

    @Transactional
    public void delete(Long id) {
        log.debug("INIT - AdminUserService -> delete() - id={}", id);
        User user = find(id);
        if (id.equals(currentUserProvider.id())) {
            throw new BusinessException(ErrorCode.USER_SELF_ACTION,
                    "No puedes eliminar tu propio perfil");
        }
        if (user.getRole() == Role.ADMIN) {
            throw new BusinessException(ErrorCode.USER_PROTECTED);
        }
        if (articleRepository.existsByAuthorId(id) || revisionRepository.existsByEditorId(id)) {
            throw new BusinessException(ErrorCode.USER_IN_USE);
        }

        String email = user.getEmail();
        refreshTokenRepository.deleteAllByUserId(id);
        userRepository.delete(user);
        userRepository.flush();
        auditService.recordCurrent("user.delete", "user", id, "Perfil eliminado: " + email);
        log.info("END - AdminUserService -> delete() - id={}", id);
    }

    private User find(Long id) {
        return userRepository.findById(id)
                .orElseThrow(() -> new BusinessException(ErrorCode.USER_NOT_FOUND));
    }

    private void requireAcceptablePassword(String password) {
        if (!PasswordPolicy.isAcceptable(password)) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR,
                    "La contraseña debe tener entre 12 y 200 caracteres");
        }
    }

    private String normalizeEmail(String email) {
        return email.trim().toLowerCase(Locale.ROOT);
    }

    private Specification<User> buildSpecification(String q, AdminRole role, AdminUserStatus status) {
        return (root, query, criteriaBuilder) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (role != null) {
                predicates.add(criteriaBuilder.equal(root.get("role"), Role.valueOf(role.name())));
            }
            if (status != null) {
                predicates.add(criteriaBuilder.equal(root.get("status"),
                        UserStatus.valueOf(status.name())));
            }
            if (StringUtils.hasText(q)) {
                String like = "%" + q.trim().toLowerCase(Locale.ROOT) + "%";
                predicates.add(criteriaBuilder.or(
                        criteriaBuilder.like(criteriaBuilder.lower(root.get("displayName")), like),
                        criteriaBuilder.like(criteriaBuilder.lower(root.get("email")), like)));
            }
            return criteriaBuilder.and(predicates.toArray(Predicate[]::new));
        };
    }

    private AdminUser toAdminUser(User user) {
        AdminUser response = new AdminUser();
        response.setId(user.getId());
        response.setEmail(user.getEmail());
        response.setDisplayName(user.getDisplayName());
        response.setRole(AdminRole.valueOf(user.getRole().name()));
        response.setStatus(AdminUserStatus.valueOf(user.getStatus().name()));
        response.setTwoFactorEnabled(user.isTotpEnabled());
        response.setCreatedAt(user.getCreatedAt());
        response.setUpdatedAt(user.getUpdatedAt());
        return response;
    }
}
