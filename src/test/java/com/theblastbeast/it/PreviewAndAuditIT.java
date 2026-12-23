package com.theblastbeast.it;

import static org.assertj.core.api.Assertions.assertThat;

import com.theblastbeast.domain.entity.Role;
import com.theblastbeast.domain.entity.User;
import com.theblastbeast.domain.vo.AdminArticleDetail;
import com.theblastbeast.domain.vo.AdminArticleStatus;
import com.theblastbeast.domain.vo.ArticleDetail;
import com.theblastbeast.domain.vo.AuditEntry;
import com.theblastbeast.domain.vo.AuditPage;
import com.theblastbeast.domain.vo.AuthResponse;
import com.theblastbeast.domain.vo.InvitationCreatedResponse;
import com.theblastbeast.domain.vo.PreviewLinkResponse;
import com.theblastbeast.util.TokenUtils;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;

@DisplayName("Redacción: previsualización y auditoría")
class PreviewAndAuditIT extends AbstractIntegrationTest {

    private static final String EDITOR_EMAIL = "redactor@theblastbeast.com";
    private static final String EDITOR_PASSWORD = "Redactor2026!";
    private static final String OTHER_EMAIL = "otro-redactor@theblastbeast.com";
    private static final String OTHER_PASSWORD = "OtroRedactor2026!";

    private User admin;
    private User editor;
    private User otherEditor;

    @BeforeEach
    void seedData() {
        admin = seedAdmin();
        editor = seedUser(EDITOR_EMAIL, EDITOR_PASSWORD, Role.EDITOR);
        otherEditor = seedUser(OTHER_EMAIL, OTHER_PASSWORD, Role.EDITOR);
        seedCategory("noticias", "Noticias");
        seedBand("metallica", "Metallica");
        seedTag("gira", "Gira");
    }

    @Test
    @DisplayName("enlace de previsualización público con cabeceras seguras y sin indexar")
    void enlaceDePrevisualizacion() {
        String adminToken = loginAsAdmin();
        String editorToken = login(EDITOR_EMAIL, EDITOR_PASSWORD);
        String otherToken = login(OTHER_EMAIL, OTHER_PASSWORD);

        AdminArticleDetail draft = createArticle(editorToken, "Avance exclusivo");
        String base = "/api/v1/admin/articles/" + draft.getId();
        uploadCover(editorToken, draft.getId());
        assertThat(post(editorToken, base + "/submit-review").getBody().getStatus())
                .isEqualTo(AdminArticleStatus.IN_REVIEW);
        assertThat(getDetail(editorToken, draft.getId()).getPreviewActive()).isFalse();

        // Otro redactor no puede gestionar el enlace.
        assertForbidden(postProblem(otherToken, base + "/preview-link"));

        ResponseEntity<PreviewLinkResponse> created = rest.exchange(
                base + "/preview-link", HttpMethod.POST,
                new HttpEntity<>(jsonHeaders(editorToken)), PreviewLinkResponse.class);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(created.getBody().getUrl())
                .startsWith("https://theblastbeast.test/previsualizacion/");
        assertThat(created.getBody().getCreatedAt()).isNotNull();
        String token = tokenFrom(created.getBody().getUrl());

        String storedHash = jdbcTemplate.queryForObject(
                "select preview_token_hash from articles where id = ?",
                String.class, draft.getId());
        assertThat(storedHash).hasSize(64).isNotEqualTo(token);
        assertThat(storedHash).isEqualTo(TokenUtils.sha256Hex(token));
        assertThat(getDetail(editorToken, draft.getId()).getPreviewActive()).isTrue();

        // Público, sin autenticación y con cabeceras para no cachear ni indexar.
        ResponseEntity<ArticleDetail> preview = rest.getForEntity(
                "/api/v1/preview/" + token, ArticleDetail.class);
        assertThat(preview.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(preview.getBody()).isNotNull();
        assertThat(preview.getBody().getTitle()).isEqualTo("Avance exclusivo");
        assertThat(preview.getBody().getCover()).isNotNull();
        assertThat(preview.getHeaders().getFirst(HttpHeaders.CACHE_CONTROL))
                .isEqualTo("no-store");
        assertThat(preview.getHeaders().getFirst("X-Robots-Tag"))
                .isEqualTo("noindex, nofollow");

        // El artículo en revisión sigue sin estar publicado en la API pública.
        ResponseEntity<ProblemDetail> publicArticle = rest.getForEntity(
                "/api/v1/articles/" + draft.getSlug(), ProblemDetail.class);
        assertThat(publicArticle.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

        // Regenerar invalida el token anterior.
        ResponseEntity<PreviewLinkResponse> regenerated = rest.exchange(
                base + "/preview-link", HttpMethod.POST,
                new HttpEntity<>(jsonHeaders(editorToken)), PreviewLinkResponse.class);
        assertThat(regenerated.getStatusCode()).isEqualTo(HttpStatus.OK);
        String newToken = tokenFrom(regenerated.getBody().getUrl());
        assertThat(newToken).isNotEqualTo(token);
        ResponseEntity<ProblemDetail> oldToken = rest.getForEntity(
                "/api/v1/preview/" + token, ProblemDetail.class);
        assertThat(oldToken.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(oldToken.getBody().getProperties()).containsEntry("code", "PREV-001");
        assertThat(rest.getForEntity("/api/v1/preview/" + newToken, ArticleDetail.class)
                .getStatusCode()).isEqualTo(HttpStatus.OK);

        // Revocar desactiva el enlace y un segundo intento devuelve 404.
        ResponseEntity<Void> revoked = rest.exchange(
                base + "/preview-link", HttpMethod.DELETE,
                new HttpEntity<>(jsonHeaders(editorToken)), Void.class);
        assertThat(revoked.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(getDetail(editorToken, draft.getId()).getPreviewActive()).isFalse();
        assertThat(rest.getForEntity("/api/v1/preview/" + newToken, ProblemDetail.class)
                .getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        ResponseEntity<ProblemDetail> revokeAgain = rest.exchange(
                base + "/preview-link", HttpMethod.DELETE,
                new HttpEntity<>(jsonHeaders(editorToken)), ProblemDetail.class);
        assertThat(revokeAgain.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(revokeAgain.getBody().getProperties()).containsEntry("code", "PREV-001");

        // El administrador también puede gestionar enlaces de artículos ajenos.
        assertThat(rest.exchange(base + "/preview-link", HttpMethod.POST,
                new HttpEntity<>(jsonHeaders(adminToken)), PreviewLinkResponse.class)
                .getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(rest.exchange(base + "/preview-link", HttpMethod.DELETE,
                new HttpEntity<>(jsonHeaders(adminToken)), Void.class)
                .getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);

        // Token inexistente.
        ResponseEntity<ProblemDetail> unknown = rest.getForEntity(
                "/api/v1/preview/desconocido", ProblemDetail.class);
        assertThat(unknown.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(unknown.getBody().getProperties()).containsEntry("code", "PREV-001");
    }

    @Test
    @DisplayName("registro de auditoría paginado con actor, entidad y acciones")
    void registroDeAuditoria() {
        String adminToken = loginAsAdmin();
        String editorToken = login(EDITOR_EMAIL, EDITOR_PASSWORD);

        AdminArticleDetail article = createArticle(adminToken, "Noticia auditada");
        String base = "/api/v1/admin/articles/" + article.getId();
        ResponseEntity<AdminArticleDetail> updated = rest.exchange(
                base,
                HttpMethod.PUT,
                new HttpEntity<>(readyRequest("Noticia auditada y editada"), jsonHeaders(adminToken)),
                AdminArticleDetail.class);
        assertThat(updated.getStatusCode()).isEqualTo(HttpStatus.OK);
        uploadCover(adminToken, article.getId());
        rest.exchange(base + "/preview-link", HttpMethod.POST,
                new HttpEntity<>(jsonHeaders(adminToken)), PreviewLinkResponse.class);
        rest.exchange(base + "/preview-link", HttpMethod.DELETE,
                new HttpEntity<>(jsonHeaders(adminToken)), Void.class);

        ResponseEntity<InvitationCreatedResponse> invitation = rest.exchange(
                "/api/v1/admin/users/invitations",
                HttpMethod.POST,
                new HttpEntity<>(Map.of(
                        "displayName", "Nueva Redactora",
                        "email", "nueva@theblastbeast.com"), jsonHeaders(adminToken)),
                InvitationCreatedResponse.class);
        assertThat(invitation.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        String marker = "/admin/invitar/";
        String invitationUrl = invitation.getBody().getInvitationUrl();
        String inviteToken = invitationUrl.substring(invitationUrl.indexOf(marker) + marker.length());
        ResponseEntity<AuthResponse> accepted = rest.postForEntity(
                "/api/v1/auth/invitations/accept",
                Map.of("token", inviteToken, "password", "NuevaClave2026!"),
                AuthResponse.class);
        assertThat(accepted.getStatusCode()).isEqualTo(HttpStatus.OK);

        AdminArticleDetail editorArticle = createArticle(editorToken, "Pieza del redactor");
        uploadCover(editorToken, editorArticle.getId());
        assertThat(post(editorToken,
                "/api/v1/admin/articles/" + editorArticle.getId() + "/submit-review")
                .getStatusCode()).isEqualTo(HttpStatus.OK);

        ResponseEntity<AuditPage> page = rest.exchange(
                "/api/v1/admin/audit?page=0&size=5",
                HttpMethod.GET,
                new HttpEntity<>(jsonHeaders(adminToken)),
                AuditPage.class);
        assertThat(page.getStatusCode()).isEqualTo(HttpStatus.OK);
        AuditPage body = page.getBody();
        assertThat(body).isNotNull();
        assertThat(body.getContent()).hasSize(5);
        assertThat(body.getSize()).isEqualTo(5);
        assertThat(body.getPage()).isZero();
        assertThat(body.getFirst()).isTrue();
        assertThat(body.getTotalElements()).isGreaterThanOrEqualTo(10);
        List<AuditEntry> entries = body.getContent();
        for (int i = 1; i < entries.size(); i++) {
            assertThat(entries.get(i - 1).getId()).isGreaterThan(entries.get(i).getId());
        }
        assertThat(entries.get(0).getAction()).isEqualTo("article.submit_review");

        List<AuditEntry> all = new ArrayList<>();
        int pageNumber = 0;
        while (true) {
            ResponseEntity<AuditPage> current = rest.exchange(
                    "/api/v1/admin/audit?page=" + pageNumber + "&size=50",
                    HttpMethod.GET,
                    new HttpEntity<>(jsonHeaders(adminToken)),
                    AuditPage.class);
            assertThat(current.getStatusCode()).isEqualTo(HttpStatus.OK);
            all.addAll(current.getBody().getContent());
            if (Boolean.TRUE.equals(current.getBody().getLast())) {
                break;
            }
            pageNumber++;
        }
        assertThat(all).extracting(AuditEntry::getAction).contains(
                "article.create", "article.update", "article.cover.upload",
                "article.preview_link.create", "article.preview_link.revoke",
                "invitation.create", "invitation.accept", "article.submit_review");

        AuditEntry createEntry = all.stream()
                .filter(entry -> "article.create".equals(entry.getAction())
                        && article.getId().equals(entry.getEntityId()))
                .findFirst()
                .orElseThrow();
        assertThat(createEntry.getActorId()).isEqualTo(admin.getId());
        assertThat(createEntry.getActorName()).isEqualTo(admin.getDisplayName());
        assertThat(createEntry.getEntityType()).isEqualTo("article");
        assertThat(createEntry.getSummary()).contains("Noticia auditada");
        assertThat(createEntry.getCreatedAt()).isNotNull();

        AuditEntry acceptEntry = all.stream()
                .filter(entry -> "invitation.accept".equals(entry.getAction()))
                .findFirst()
                .orElseThrow();
        assertThat(acceptEntry.getActorName()).isEqualTo("Nueva Redactora");
        assertThat(acceptEntry.getEntityType()).isEqualTo("user");

        ResponseEntity<ProblemDetail> forbidden = rest.exchange(
                "/api/v1/admin/audit",
                HttpMethod.GET,
                new HttpEntity<>(jsonHeaders(editorToken)),
                ProblemDetail.class);
        assertThat(forbidden.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(forbidden.getBody().getProperties()).containsEntry("code", "AUTH-003");
    }

    private AdminArticleDetail createArticle(String token, String title) {
        ResponseEntity<AdminArticleDetail> response = rest.exchange(
                "/api/v1/admin/articles",
                HttpMethod.POST,
                new HttpEntity<>(readyRequest(title), jsonHeaders(token)),
                AdminArticleDetail.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(response.getBody()).isNotNull();
        return response.getBody();
    }

    private Map<String, Object> readyRequest(String title) {
        Map<String, Object> request = new HashMap<>();
        request.put("title", title);
        request.put("excerpt", "Entradilla de " + title);
        request.put("bodyMd", "## " + title + "\n\nContenido de la noticia.");
        request.put("categoryId", categoryRepository.findBySlug("noticias").orElseThrow().getId());
        request.put("bandNames", List.of("Metallica"));
        request.put("tagNames", List.of("Gira"));
        return request;
    }

    private AdminArticleDetail getDetail(String token, Long id) {
        ResponseEntity<AdminArticleDetail> response = rest.exchange(
                "/api/v1/admin/articles/" + id,
                HttpMethod.GET,
                new HttpEntity<>(jsonHeaders(token)),
                AdminArticleDetail.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        return response.getBody();
    }

    private ResponseEntity<AdminArticleDetail> post(String token, String url) {
        return rest.exchange(url, HttpMethod.POST, new HttpEntity<>(jsonHeaders(token)),
                AdminArticleDetail.class);
    }

    private ResponseEntity<ProblemDetail> postProblem(String token, String url) {
        return rest.exchange(url, HttpMethod.POST, new HttpEntity<>(jsonHeaders(token)),
                ProblemDetail.class);
    }

    private String tokenFrom(String url) {
        return url.substring(url.lastIndexOf('/') + 1);
    }

    private void assertForbidden(ResponseEntity<ProblemDetail> response) {
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().getProperties()).containsEntry("code", "AUTH-003");
    }
}
