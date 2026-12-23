package com.theblastbeast.service;

import com.theblastbeast.domain.entity.Article;
import com.theblastbeast.domain.entity.ArticleStatus;
import com.theblastbeast.domain.entity.MediaAsset;
import com.theblastbeast.domain.entity.Release;
import com.theblastbeast.domain.entity.Role;
import com.theblastbeast.domain.vo.AdminArticleSummary;
import com.theblastbeast.domain.vo.AdminDashboard;
import com.theblastbeast.mapper.AdminArticleMapper;
import com.theblastbeast.mapper.ReleaseMapper;
import com.theblastbeast.repository.ArticleRepository;
import com.theblastbeast.repository.ReleaseRepository;
import com.theblastbeast.security.CurrentUserProvider;
import com.theblastbeast.security.UserPrincipal;
import com.theblastbeast.util.MadridTime;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.Join;
import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Resumen del panel de redacción. Los administradores ven todos los artículos;
 * los redactores solo los suyos, mientras que los lanzamientos próximos son
 * globales.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AdminDashboardService {

    private static final int LIST_LIMIT = 5;
    private static final Sort RECENT = Sort.by(
            Sort.Order.desc("updatedAt"), Sort.Order.desc("id"));
    private static final Sort NEXT_SCHEDULED = Sort.by(
            Sort.Order.asc("scheduledAt"), Sort.Order.asc("id"));

    private final ArticleRepository articleRepository;
    private final ReleaseRepository releaseRepository;
    private final AdminArticleMapper articleMapper;
    private final ReleaseMapper releaseMapper;
    private final MediaService mediaService;
    private final CurrentUserProvider currentUserProvider;
    private final Clock clock;

    @Transactional(readOnly = true)
    public AdminDashboard getDashboard() {
        UserPrincipal principal = currentUserProvider.principal();
        Long authorId = principal.role() == Role.ADMIN ? null : principal.id();

        Specification<Article> drafts = draftsSpec(authorId);
        Specification<Article> inReview = inReviewSpec(authorId);
        Specification<Article> scheduled = scheduledSpec(authorId);
        Specification<Article> missingCover = missingCoverSpec(authorId);
        Specification<Article> missingAlt = missingAltSpec(authorId);

        AdminDashboard response = new AdminDashboard();
        response.setDraftsCount((int) articleRepository.count(drafts));
        response.setInReviewCount((int) articleRepository.count(inReview));
        response.setScheduledCount((int) articleRepository.count(scheduled));
        response.setMissingCoverCount((int) articleRepository.count(missingCover));
        response.setMissingAltCount((int) articleRepository.count(missingAlt));

        response.setDrafts(toSummaries(find(drafts, RECENT)));
        response.setInReview(toSummaries(find(inReview, RECENT)));
        response.setScheduled(toSummaries(find(scheduled, NEXT_SCHEDULED)));
        response.setMissingCover(toSummaries(find(missingCover, RECENT)));
        response.setMissingAlt(toSummaries(find(missingAlt, RECENT)));

        LocalDate today = MadridTime.today(clock);
        List<Release> releases = releaseRepository
                .findByHiddenFalseAndReleaseDateGreaterThanEqualOrderByReleaseDateAscTitleAsc(today)
                .stream()
                .limit(LIST_LIMIT)
                .toList();
        response.setUpcomingReleases(releases.stream().map(releaseMapper::toSummary).toList());

        log.debug("END - AdminDashboardService -> getDashboard() - drafts={}, inReview={}, scheduled={}",
                response.getDraftsCount(), response.getInReviewCount(), response.getScheduledCount());
        return response;
    }

    private Specification<Article> draftsSpec(Long authorId) {
        return (root, query, cb) -> cb.and(
                authorPredicate(root, cb, authorId),
                cb.equal(root.get("status"), ArticleStatus.DRAFT));
    }

    private Specification<Article> inReviewSpec(Long authorId) {
        return (root, query, cb) -> cb.and(
                authorPredicate(root, cb, authorId),
                cb.equal(root.get("status"), ArticleStatus.IN_REVIEW),
                cb.isNull(root.get("scheduledAt")));
    }

    private Specification<Article> scheduledSpec(Long authorId) {
        return (root, query, cb) -> cb.and(
                authorPredicate(root, cb, authorId),
                cb.equal(root.get("status"), ArticleStatus.IN_REVIEW),
                cb.isNotNull(root.get("scheduledAt")));
    }

    private Specification<Article> missingCoverSpec(Long authorId) {
        return (root, query, cb) -> cb.and(
                authorPredicate(root, cb, authorId),
                cb.notEqual(root.get("status"), ArticleStatus.ARCHIVED),
                cb.isNull(root.get("coverMedia")));
    }

    private Specification<Article> missingAltSpec(Long authorId) {
        return (root, query, cb) -> {
            Join<Article, MediaAsset> cover = root.join("coverMedia", JoinType.INNER);
            return cb.and(
                    authorPredicate(root, cb, authorId),
                    cb.notEqual(root.get("status"), ArticleStatus.ARCHIVED),
                    cb.or(
                            cb.isNull(cover.get("altText")),
                            cb.equal(cb.trim(cover.get("altText")), "")));
        };
    }

    private Predicate authorPredicate(Root<Article> root, CriteriaBuilder cb, Long authorId) {
        if (authorId == null) {
            return cb.conjunction();
        }
        return cb.equal(root.get("author").get("id"), authorId);
    }

    private List<Article> find(Specification<Article> spec, Sort sort) {
        return articleRepository.findAll(spec, PageRequest.of(0, LIST_LIMIT, sort)).getContent();
    }

    private List<AdminArticleSummary> toSummaries(List<Article> articles) {
        return articles.stream().map(article -> {
            AdminArticleSummary summary = articleMapper.toSummary(article);
            summary.setCover(mediaService.toSummary(article.getCoverMedia()));
            return summary;
        }).toList();
    }
}
