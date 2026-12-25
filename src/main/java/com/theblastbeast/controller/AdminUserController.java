package com.theblastbeast.controller;

import com.theblastbeast.api.AdminUsersApiDelegate;
import com.theblastbeast.domain.vo.AdminInvitation;
import com.theblastbeast.domain.vo.AdminRole;
import com.theblastbeast.domain.vo.AdminUser;
import com.theblastbeast.domain.vo.AdminUserPage;
import com.theblastbeast.domain.vo.AdminUserPasswordRequest;
import com.theblastbeast.domain.vo.AdminUserStatus;
import com.theblastbeast.domain.vo.AdminUserUpdateRequest;
import com.theblastbeast.domain.vo.InvitationCreateRequest;
import com.theblastbeast.domain.vo.InvitationCreatedResponse;
import com.theblastbeast.service.AdminUserService;
import com.theblastbeast.service.InvitationService;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class AdminUserController implements AdminUsersApiDelegate {

    private final AdminUserService adminUserService;
    private final InvitationService invitationService;

    @Override
    public ResponseEntity<AdminUserPage> listAdminUsers(Integer page, Integer size, String q,
            AdminRole role, AdminUserStatus status) {
        return ResponseEntity.ok(adminUserService.list(page, size, q, role, status));
    }

    @Override
    public ResponseEntity<List<AdminInvitation>> listAdminInvitations() {
        return ResponseEntity.ok(invitationService.list());
    }

    @Override
    public ResponseEntity<InvitationCreatedResponse> createAdminInvitation(
            InvitationCreateRequest invitationCreateRequest) {
        log.debug("INIT - AdminUserController -> createAdminInvitation()");
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(invitationService.create(invitationCreateRequest));
    }

    @Override
    public ResponseEntity<Void> revokeAdminInvitation(Long id) {
        invitationService.revoke(id);
        return ResponseEntity.noContent().build();
    }

    @Override
    public ResponseEntity<AdminUser> updateAdminUser(Long id, AdminUserUpdateRequest request) {
        return ResponseEntity.ok(adminUserService.update(id, request));
    }

    @Override
    public ResponseEntity<Void> resetAdminUserPassword(Long id, AdminUserPasswordRequest request) {
        adminUserService.resetPassword(id, request);
        return ResponseEntity.noContent().build();
    }

    @Override
    public ResponseEntity<Void> resetAdminUserTwoFactor(Long id) {
        adminUserService.resetTwoFactor(id);
        return ResponseEntity.noContent().build();
    }

    @Override
    public ResponseEntity<Void> deleteAdminUser(Long id) {
        adminUserService.delete(id);
        return ResponseEntity.noContent().build();
    }
}
