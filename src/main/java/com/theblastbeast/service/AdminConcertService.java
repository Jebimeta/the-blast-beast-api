package com.theblastbeast.service;

import com.theblastbeast.domain.entity.Concert;
import com.theblastbeast.domain.entity.Venue;
import com.theblastbeast.domain.vo.AdminConcertPage;
import com.theblastbeast.domain.vo.AdminConcertSummary;
import com.theblastbeast.domain.vo.ConcertCurationRequest;
import com.theblastbeast.domain.vo.ConcertSyncRunSummary;
import com.theblastbeast.exception.BusinessException;
import com.theblastbeast.exception.ErrorCode;
import com.theblastbeast.mapper.ConcertMapper;
import com.theblastbeast.repository.ConcertRepository;
import com.theblastbeast.repository.ConcertSyncRunRepository;
import com.theblastbeast.util.MadridTime;
import jakarta.persistence.criteria.Join;
import jakarta.persistence.criteria.Predicate;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

/**
 * Curación editorial de la agenda: listado privado, ocultación/destacado y
 * consulta del historial de sincronizaciones.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AdminConcertService {

    private static final int DEFAULT_PAGE_SIZE = 20;
    private static final int MAX_PAGE_SIZE = 100;
    private static final int DEFAULT_SYNC_RUNS = 10;
    private static final int MAX_SYNC_RUNS = 50;

    private final ConcertRepository concertRepository;
    private final ConcertSyncRunRepository syncRunRepository;
    private final ConcertMapper concertMapper;
    private final Clock clock;

    @Transactional(readOnly = true)
    public AdminConcertPage list(Integer page, Integer size, String q, Boolean hidden,
            Boolean featured, Boolean includePast) {
        int safePage = page == null ? 0 : Math.max(page, 0);
        int safeSize = size == null
                ? DEFAULT_PAGE_SIZE
                : Math.min(Math.max(size, 1), MAX_PAGE_SIZE);

        Page<Concert> result = concertRepository.findAll(
                specification(q, hidden, featured, Boolean.TRUE.equals(includePast)),
                PageRequest.of(safePage, safeSize,
                        Sort.by("startAt").ascending().and(Sort.by("id").ascending())));

        AdminConcertPage response = new AdminConcertPage();
        response.setContent(result.getContent().stream()
                .map(concertMapper::toAdminSummary)
                .toList());
        response.setPage(result.getNumber());
        response.setSize(result.getSize());
        response.setTotalElements(result.getTotalElements());
        response.setTotalPages(result.getTotalPages());
        response.setFirst(result.isFirst());
        response.setLast(result.isLast());

        log.debug("END - AdminConcertService -> list() - {} conciertos",
                result.getNumberOfElements());
        return response;
    }

    @Transactional
    public AdminConcertSummary curate(Long id, ConcertCurationRequest request) {
        if (request == null || (request.getHidden() == null && request.getFeatured() == null)) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR,
                    "Indica al menos hidden o featured");
        }
        Concert concert = concertRepository.findByIdWithDetails(id)
                .orElseThrow(() -> new BusinessException(ErrorCode.CONCERT_NOT_FOUND));

        if (request.getHidden() != null) {
            concert.setHidden(request.getHidden());
        }
        if (request.getFeatured() != null) {
            concert.setFeatured(request.getFeatured());
        }
        concertRepository.saveAndFlush(concert);
        log.info("END - AdminConcertService -> curate() - id={}, hidden={}, featured={}",
                id, concert.isHidden(), concert.isFeatured());
        return concertMapper.toAdminSummary(concert);
    }

    @Transactional(readOnly = true)
    public List<ConcertSyncRunSummary> syncRuns(Integer limit) {
        int safeLimit = limit == null
                ? DEFAULT_SYNC_RUNS
                : Math.min(Math.max(limit, 1), MAX_SYNC_RUNS);
        return syncRunRepository.findAll(PageRequest.of(0, safeLimit,
                        Sort.by("startedAt").descending().and(Sort.by("id").descending())))
                .getContent().stream()
                .map(concertMapper::toSyncRunSummary)
                .toList();
    }

    private Specification<Concert> specification(String q, Boolean hidden, Boolean featured,
            boolean includePast) {
        return (root, query, builder) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (!includePast) {
                predicates.add(builder.greaterThanOrEqualTo(root.get("startAt"),
                        MadridTime.startOfDay(MadridTime.today(clock))));
            }
            if (StringUtils.hasText(q)) {
                String like = "%" + q.trim().toLowerCase(Locale.ROOT) + "%";
                Join<Concert, Venue> venue = root.join("venue");
                predicates.add(builder.or(
                        builder.like(builder.lower(root.get("title")), like),
                        builder.like(builder.lower(venue.get("name")), like),
                        builder.like(builder.lower(venue.get("city")), like)));
            }
            if (hidden != null) {
                predicates.add(builder.equal(root.get("hidden"), hidden));
            }
            if (featured != null) {
                predicates.add(builder.equal(root.get("featured"), featured));
            }
            return builder.and(predicates.toArray(Predicate[]::new));
        };
    }
}
