package com.theblastbeast.controller;

import com.theblastbeast.api.AdminAuditApiDelegate;
import com.theblastbeast.domain.vo.AuditPage;
import com.theblastbeast.service.AuditService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class AdminAuditController implements AdminAuditApiDelegate {

    private final AuditService auditService;

    @Override
    public ResponseEntity<AuditPage> listAuditEntries(Integer page, Integer size) {
        return ResponseEntity.ok(auditService.list(page, size));
    }
}
