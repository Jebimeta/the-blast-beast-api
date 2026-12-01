package com.theblastbeast.controller;

import com.theblastbeast.api.AdminConcertsApiDelegate;
import com.theblastbeast.domain.vo.AdminConcertPage;
import com.theblastbeast.domain.vo.AdminConcertSummary;
import com.theblastbeast.domain.vo.ConcertCurationRequest;
import com.theblastbeast.domain.vo.ConcertSyncResult;
import com.theblastbeast.domain.vo.ConcertSyncRunSummary;
import com.theblastbeast.service.AdminConcertService;
import com.theblastbeast.service.ConcertSyncService;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class AdminConcertController implements AdminConcertsApiDelegate {

    private final ConcertSyncService concertSyncService;
    private final AdminConcertService adminConcertService;

    @Override
    public ResponseEntity<ConcertSyncResult> syncConcerts() {
        log.info("INIT - AdminConcertController -> syncConcerts()");
        ConcertSyncResult result = concertSyncService.sync();
        log.info("END - AdminConcertController -> syncConcerts() - status={}", result.getStatus());
        return ResponseEntity.ok(result);
    }

    @Override
    public ResponseEntity<AdminConcertPage> listAdminConcerts(Integer page, Integer size,
            String q, Boolean hidden, Boolean featured, Boolean includePast) {
        return ResponseEntity.ok(adminConcertService.list(page, size, q, hidden, featured,
                includePast));
    }

    @Override
    public ResponseEntity<AdminConcertSummary> curateConcert(Long id,
            ConcertCurationRequest concertCurationRequest) {
        return ResponseEntity.ok(adminConcertService.curate(id, concertCurationRequest));
    }

    @Override
    public ResponseEntity<List<ConcertSyncRunSummary>> listConcertSyncRuns(Integer limit) {
        return ResponseEntity.ok(adminConcertService.syncRuns(limit));
    }
}
