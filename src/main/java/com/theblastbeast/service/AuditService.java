package com.theblastbeast.service;

import com.theblastbeast.domain.entity.AuditLog;
import com.theblastbeast.domain.entity.Role;
import com.theblastbeast.domain.vo.AuditEntry;
import com.theblastbeast.domain.vo.AuditPage;
import com.theblastbeast.exception.BusinessException;
import com.theblastbeast.exception.ErrorCode;
import com.theblastbeast.repository.AuditLogRepository;
import com.theblastbeast.security.CurrentUserProvider;
import com.theblastbeast.security.UserPrincipal;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Registro de auditoría de la redacción. Guarda Instantánea del actor
 * ({@code actorId} + {@code actorName}) para que el histórico sobreviva a
 * cambios de nombre o bajas de perfil.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AuditService {

    public static final String SYSTEM_ACTOR = "Sistema";

    private static final int DEFAULT_PAGE_SIZE = 20;
    private static final int MAX_PAGE_SIZE = 50;
    private static final int MAX_SUMMARY_LENGTH = 500;

    private final AuditLogRepository auditLogRepository;
    private final CurrentUserProvider currentUserProvider;

    public void recordCurrent(String action, String entityType, Long entityId, String summary) {
        UserPrincipal principal = currentUserProvider.principal();
        record(principal.id(), principal.displayName(), action, entityType, entityId, summary);
    }

    public void recordActor(Long actorId, String actorName, String action, String entityType,
            Long entityId, String summary) {
        record(actorId, actorName, action, entityType, entityId, summary);
    }

    public void recordSystem(String action, String entityType, Long entityId, String summary) {
        record(null, SYSTEM_ACTOR, action, entityType, entityId, summary);
    }

    @Transactional(readOnly = true)
    public AuditPage list(Integer page, Integer size) {
        if (currentUserProvider.principal().role() != Role.ADMIN) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED,
                    "El registro de auditoría solo está disponible para administradores");
        }
        int safePage = page == null ? 0 : Math.max(page, 0);
        int safeSize = size == null
                ? DEFAULT_PAGE_SIZE
                : Math.min(Math.max(size, 1), MAX_PAGE_SIZE);
        Page<AuditLog> result = auditLogRepository.findAllByOrderByCreatedAtDescIdDesc(
                PageRequest.of(safePage, safeSize));

        AuditPage response = new AuditPage();
        response.setContent(result.getContent().stream().map(this::toEntry).toList());
        response.setPage(result.getNumber());
        response.setSize(result.getSize());
        response.setTotalElements(result.getTotalElements());
        response.setTotalPages(result.getTotalPages());
        response.setFirst(result.isFirst());
        response.setLast(result.isLast());
        log.debug("END - AuditService -> list() - {} entradas", result.getNumberOfElements());
        return response;
    }

    private void record(Long actorId, String actorName, String action, String entityType,
            Long entityId, String summary) {
        AuditLog entry = new AuditLog();
        entry.setActorId(actorId);
        entry.setActorName(actorName);
        entry.setAction(action);
        entry.setEntityType(entityType);
        entry.setEntityId(entityId);
        entry.setSummary(truncate(summary));
        auditLogRepository.save(entry);
    }

    private String truncate(String summary) {
        if (summary == null) {
            return "";
        }
        return summary.length() <= MAX_SUMMARY_LENGTH
                ? summary
                : summary.substring(0, MAX_SUMMARY_LENGTH);
    }

    private AuditEntry toEntry(AuditLog log) {
        AuditEntry entry = new AuditEntry();
        entry.setId(log.getId());
        entry.setActorId(log.getActorId());
        entry.setActorName(log.getActorName());
        entry.setAction(log.getAction());
        entry.setEntityType(log.getEntityType());
        entry.setEntityId(log.getEntityId());
        entry.setSummary(log.getSummary());
        entry.setCreatedAt(log.getCreatedAt());
        return entry;
    }
}
