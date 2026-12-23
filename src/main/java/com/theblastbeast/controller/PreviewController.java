package com.theblastbeast.controller;

import com.theblastbeast.api.PreviewApiDelegate;
import com.theblastbeast.domain.vo.ArticleDetail;
import com.theblastbeast.service.PreviewService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class PreviewController implements PreviewApiDelegate {

    private final PreviewService previewService;

    @Override
    public ResponseEntity<ArticleDetail> getPreviewArticle(String token) {
        return ResponseEntity.ok(previewService.get(token));
    }
}
