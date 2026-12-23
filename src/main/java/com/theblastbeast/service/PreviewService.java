package com.theblastbeast.service;

import com.theblastbeast.domain.entity.Article;
import com.theblastbeast.domain.entity.Role;
import com.theblastbeast.domain.vo.ArticleDetail;
import com.theblastbeast.domain.vo.PreviewLinkResponse;
import com.theblastbeast.exception.BusinessException;
import com.theblastbeast.exception.ErrorCode;
import com.theblastbeast.mapper.ArticleMapper;
import com.theblastbeast.properties.SiteProperties;
import com.theblastbeast.repository.ArticleRepository;
import com.theblastbeast.security.CurrentUserProvider;
import com.theblastbeast.security.UserPrincipal;
import com.theblastbeast.util.TokenUtils;
import java.time.OffsetDateTime;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Enlaces de previsualización de artículos. El token solo se guarda hasheado
 * y permite leer el artículo en cualquier estado editorial sin autenticación.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PreviewService {

    private static final int TOKEN_BYTES = 32;

    private final ArticleRepository articleRepository;
    private final ArticleMapper articleMapper;
    private final MediaService mediaService;
    private final SiteProperties siteProperties;
    private final AuditService auditService;
    private final CurrentUserProvider currentUserProvider;

    @Transactional
    public PreviewLinkResponse create(Long articleId) {
        log.debug("INIT - PreviewService -> create() - article={}", articleId);
        Article article = findForView(articleId);
        String rawToken = TokenUtils.generate(TOKEN_BYTES);
        OffsetDateTime now = OffsetDateTime.now();
        article.setPreviewTokenHash(TokenUtils.sha256Hex(rawToken));
        article.setPreviewCreatedAt(now);
        articleRepository.save(article);
        auditService.recordCurrent("article.preview_link.create", "article", article.getId(),
                "Enlace de previsualización creado: " + article.getTitle());

        PreviewLinkResponse response = new PreviewLinkResponse();
        response.setUrl(previewUrl(rawToken));
        response.setCreatedAt(now);
        log.info("END - PreviewService -> create() - article={}", articleId);
        return response;
    }

    @Transactional
    public void revoke(Long articleId) {
        log.debug("INIT - PreviewService -> revoke() - article={}", articleId);
        Article article = findForView(articleId);
        if (article.getPreviewTokenHash() == null) {
            throw new BusinessException(ErrorCode.PREVIEW_LINK_NOT_FOUND);
        }
        article.setPreviewTokenHash(null);
        article.setPreviewCreatedAt(null);
        articleRepository.save(article);
        auditService.recordCurrent("article.preview_link.revoke", "article", article.getId(),
                "Enlace de previsualización revocado: " + article.getTitle());
        log.info("END - PreviewService -> revoke() - article={}", articleId);
    }

    @Transactional(readOnly = true)
    public ArticleDetail get(String rawToken) {
        String hash = TokenUtils.sha256Hex(rawToken == null ? "" : rawToken);
        Article article = articleRepository.findByPreviewTokenHash(hash)
                .orElseThrow(() -> new BusinessException(ErrorCode.PREVIEW_LINK_NOT_FOUND));
        ArticleDetail detail = articleMapper.toDetail(article);
        detail.setCover(mediaService.toSummary(article.getCoverMedia()));
        return detail;
    }

    private Article findForView(Long articleId) {
        Article article = articleRepository.findById(articleId)
                .orElseThrow(() -> new BusinessException(ErrorCode.ARTICLE_NOT_FOUND));
        UserPrincipal principal = currentUserProvider.principal();
        if (principal.role() != Role.ADMIN
                && !belongsTo(article, principal.id())) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED,
                    "Solo puedes gestionar la previsualización de tus propios artículos");
        }
        return article;
    }

    private boolean belongsTo(Article article, Long userId) {
        return article.getAuthor() != null && userId.equals(article.getAuthor().getId());
    }

    private String previewUrl(String rawToken) {
        String base = siteProperties.baseUrl();
        if (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base + "/previsualizacion/" + rawToken;
    }
}
