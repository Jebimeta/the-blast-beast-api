package com.theblastbeast.service;

import com.theblastbeast.domain.entity.Article;
import com.theblastbeast.domain.entity.ArticleStatus;
import com.theblastbeast.repository.ArticleRepository;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

/**
 * Publica los artículos programados cuya fecha ya ha vencido. Se invoca desde
 * el job periódico y directamente desde tests o tareas manuales.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ScheduledPublishingService {

    private final ArticleRepository articleRepository;
    private final AuditService auditService;
    private final Clock clock;

    @Transactional
    public int publishDue() {
        OffsetDateTime now = OffsetDateTime.now(clock);
        List<Article> due = articleRepository
                .findByStatusAndScheduledAtLessThanEqualOrderByScheduledAtAsc(
                        ArticleStatus.IN_REVIEW, now);
        int published = 0;
        for (Article article : due) {
            if (!isReady(article)) {
                log.warn("El artículo programado {} no está listo; se omite", article.getId());
                continue;
            }
            OffsetDateTime scheduledAt = article.getScheduledAt();
            article.setStatus(ArticleStatus.PUBLISHED);
            article.setPublishedAt(scheduledAt);
            article.setScheduledAt(null);
            articleRepository.save(article);
            auditService.recordSystem("article.publish_scheduled", "article", article.getId(),
                    "Artículo publicado según programación: " + article.getTitle());
            published++;
        }
        if (published > 0) {
            log.info("Publicados {} artículos programados", published);
        }
        return published;
    }

    private boolean isReady(Article article) {
        return StringUtils.hasText(article.getTitle())
                && StringUtils.hasText(article.getExcerpt())
                && StringUtils.hasText(article.getBodyMd())
                && article.getCategory() != null
                && article.getCoverMedia() != null;
    }
}
