package com.theblastbeast.controller;

import com.theblastbeast.api.AdminDashboardApiDelegate;
import com.theblastbeast.domain.vo.AdminDashboard;
import com.theblastbeast.service.AdminDashboardService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class AdminDashboardController implements AdminDashboardApiDelegate {

    private final AdminDashboardService adminDashboardService;

    @Override
    public ResponseEntity<AdminDashboard> getAdminDashboard() {
        return ResponseEntity.ok(adminDashboardService.getDashboard());
    }
}
