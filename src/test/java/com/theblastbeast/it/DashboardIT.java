package com.theblastbeast.it;

import static org.assertj.core.api.Assertions.assertThat;

import com.theblastbeast.domain.entity.ArticleStatus;
import com.theblastbeast.domain.entity.Release;
import com.theblastbeast.domain.entity.ReleaseKind;
import com.theblastbeast.domain.entity.Role;
import com.theblastbeast.domain.entity.User;
import com.theblastbeast.domain.vo.AdminArticleDetail;
import com.theblastbeast.domain.vo.AdminDashboard;
import com.theblastbeast.service.ReleaseGenre;
import com.theblastbeast.util.MadridTime;
import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

@DisplayName("Redacción: panel de resumen (dashboard)")
class DashboardIT extends AbstractIntegrationTest {

    private static final String EDITOR_EMAIL = "redactor@theblastbeast.com";
    private static final String EDITOR_PASSWORD = "Redactor2026!";

    private User admin;
    private User editor;

    @BeforeEach
    void seedData() {
        admin = seedAdmin();
        editor = seedUser(EDITOR_EMAIL, EDITOR_PASSWORD, Role.EDITOR);
        seedCategory("noticias", "Noticias");
        seedBand("metallica", "Metallica");
        seedTag("gira", "Gira");
    }

    @Test
    @DisplayName("contadores y listas por autor, avisos de portada/alt y lanzamientos próximos")
    void dashboardAdminVsEditor() {
        String adminToken = loginAsAdmin();
        String editorToken = login(EDITOR_EMAIL, EDITOR_PASSWORD);

        AdminArticleDetail editorDraft = createArticle(editorToken, "Borrador del redactor");

        AdminArticleDetail editorInReview = createArticle(editorToken, "En revisión del redactor");
        uploadCover(editorToken, editorInReview.getId());
        post(editorToken, "/api/v1/admin/articles/" + editorInReview.getId() + "/submit-review");

        AdminArticleDetail editorScheduled = createArticle(editorToken, "Programado del redactor");
        uploadCover(editorToken, editorScheduled.getId());
        ResponseEntity<AdminArticleDetail> scheduled = rest.exchange(
                "/api/v1/admin/articles/" + editorScheduled.getId() + "/schedule",
                HttpMethod.POST,
                new HttpEntity<>(Map.of("scheduledAt",
                        OffsetDateTime.now().plusHours(3).toString()), jsonHeaders(adminToken)),
                AdminArticleDetail.class);
        assertThat(scheduled.getStatusCode()).isEqualTo(HttpStatus.OK);

        AdminArticleDetail editorMissingAlt = createArticle(editorToken, "Publicado sin alt");
        ResponseEntity<AdminArticleDetail> withCover = uploadCover(editorToken, editorMissingAlt.getId());
        Long coverId = withCover.getBody().getCover().getId();
        jdbcTemplate.update("update media_assets set alt_text = '' where id = ?", coverId);
        assertThat(post(adminToken, "/api/v1/admin/articles/" + editorMissingAlt.getId() + "/publish")
                .getStatusCode()).isEqualTo(HttpStatus.OK);

        AdminArticleDetail adminDraft = createArticle(adminToken, "Borrador de administración");
        seedArticle("archivado-sin-portada", "Archivado sin portada", categoryRepository
                .findBySlug("noticias").orElseThrow(), admin, ArticleStatus.ARCHIVED,
                OffsetDateTime.now().minusDays(10));

        // Lanzamientos próximos: 6 futuros visibles, uno oculto y uno pasado.
        LocalDate today = MadridTime.today(Clock.systemUTC());
        for (int day = 1; day <= 6; day++) {
            seedRelease("futuro-" + day, "Futuro " + day, "Banda " + day, null,
                    ReleaseKind.ALBUM, today.plusDays(day), "Heavy Metal");
        }
        Release hidden = seedRelease("oculto", "Oculto", "Banda oculta", null,
                ReleaseKind.ALBUM, today.plusDays(1), "Heavy Metal");
        hidden.setHidden(true);
        releaseRepository.saveAndFlush(hidden);
        seedRelease("pasado", "Pasado", "Banda pasada", null,
                ReleaseKind.ALBUM, today.minusDays(1), "Heavy Metal");

        ResponseEntity<AdminDashboard> editorResponse = rest.exchange(
                "/api/v1/admin/dashboard",
                HttpMethod.GET,
                new HttpEntity<>(jsonHeaders(editorToken)),
                AdminDashboard.class);
        assertThat(editorResponse.getStatusCode()).isEqualTo(HttpStatus.OK);
        AdminDashboard editorDash = editorResponse.getBody();
        assertThat(editorDash).isNotNull();
        assertThat(editorDash.getDraftsCount()).isEqualTo(1);
        assertThat(editorDash.getInReviewCount()).isEqualTo(1);
        assertThat(editorDash.getScheduledCount()).isEqualTo(1);
        assertThat(editorDash.getMissingCoverCount()).isEqualTo(1);
        assertThat(editorDash.getMissingAltCount()).isEqualTo(1);
        assertThat(editorDash.getDrafts()).extracting("id")
                .containsExactly(editorDraft.getId());
        assertThat(editorDash.getInReview()).extracting("id")
                .containsExactly(editorInReview.getId());
        assertThat(editorDash.getScheduled()).extracting("id")
                .containsExactly(editorScheduled.getId());
        assertThat(editorDash.getMissingCover()).extracting("id")
                .containsExactly(editorDraft.getId());
        assertThat(editorDash.getMissingAlt()).extracting("id")
                .containsExactly(editorMissingAlt.getId());
        assertThat(editorDash.getUpcomingReleases()).hasSize(5);
        assertThat(editorDash.getUpcomingReleases()).extracting("slug")
                .containsExactly("futuro-1", "futuro-2", "futuro-3", "futuro-4", "futuro-5");

        ResponseEntity<AdminDashboard> adminResponse = rest.exchange(
                "/api/v1/admin/dashboard",
                HttpMethod.GET,
                new HttpEntity<>(jsonHeaders(adminToken)),
                AdminDashboard.class);
        assertThat(adminResponse.getStatusCode()).isEqualTo(HttpStatus.OK);
        AdminDashboard adminDash = adminResponse.getBody();
        assertThat(adminDash).isNotNull();
        assertThat(adminDash.getDraftsCount()).isEqualTo(2);
        assertThat(adminDash.getInReviewCount()).isEqualTo(1);
        assertThat(adminDash.getScheduledCount()).isEqualTo(1);
        assertThat(adminDash.getMissingCoverCount()).isEqualTo(2);
        assertThat(adminDash.getMissingAltCount()).isEqualTo(1);
        assertThat(adminDash.getDrafts()).extracting("id")
                .containsExactlyInAnyOrder(editorDraft.getId(), adminDraft.getId());
        assertThat(adminDash.getInReview()).extracting("id")
                .containsExactly(editorInReview.getId());
        assertThat(adminDash.getScheduled()).extracting("id")
                .containsExactly(editorScheduled.getId());
        assertThat(adminDash.getMissingCover()).extracting("id")
                .containsExactlyInAnyOrder(editorDraft.getId(), adminDraft.getId());
        assertThat(adminDash.getMissingAlt()).extracting("id")
                .containsExactly(editorMissingAlt.getId());
        assertThat(adminDash.getUpcomingReleases()).hasSize(5);
        assertThat(adminDash.getUpcomingReleases()).extracting("slug")
                .containsExactly("futuro-1", "futuro-2", "futuro-3", "futuro-4", "futuro-5");
    }

    @Test
    @DisplayName("el panel exige autenticación y lista los programados del más próximo al más lejano")
    void requiereAutenticacionYOrdenaProgramados() {
        ResponseEntity<String> anonymous = rest.getForEntity(
                "/api/v1/admin/dashboard", String.class);
        assertThat(anonymous.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        String adminToken = loginAsAdmin();
        AdminArticleDetail near = createArticle(adminToken, "Programado cercano");
        AdminArticleDetail far = createArticle(adminToken, "Programado lejano");
        uploadCover(adminToken, near.getId());
        uploadCover(adminToken, far.getId());

        schedule(adminToken, far.getId(), OffsetDateTime.now().plusDays(4));
        schedule(adminToken, near.getId(), OffsetDateTime.now().plusHours(2));

        AdminDashboard dashboard = rest.exchange(
                "/api/v1/admin/dashboard",
                HttpMethod.GET,
                new HttpEntity<>(jsonHeaders(adminToken)),
                AdminDashboard.class).getBody();
        assertThat(dashboard).isNotNull();
        assertThat(dashboard.getScheduledCount()).isEqualTo(2);
        assertThat(dashboard.getScheduled()).extracting("id")
                .containsExactly(near.getId(), far.getId());
    }

    private void schedule(String token, Long articleId, OffsetDateTime at) {
        ResponseEntity<AdminArticleDetail> response = rest.exchange(
                "/api/v1/admin/articles/" + articleId + "/schedule",
                HttpMethod.POST,
                new HttpEntity<>(Map.of("scheduledAt", at.toString()), jsonHeaders(token)),
                AdminArticleDetail.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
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

    private ResponseEntity<AdminArticleDetail> post(String token, String url) {
        return rest.exchange(url, HttpMethod.POST, new HttpEntity<>(jsonHeaders(token)),
                AdminArticleDetail.class);
    }
}
