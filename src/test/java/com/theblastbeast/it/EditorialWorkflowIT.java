package com.theblastbeast.it;

import static org.assertj.core.api.Assertions.assertThat;

import com.theblastbeast.domain.entity.Article;
import com.theblastbeast.domain.entity.ArticleStatus;
import com.theblastbeast.domain.entity.AuditLog;
import com.theblastbeast.domain.entity.Role;
import com.theblastbeast.domain.entity.User;
import com.theblastbeast.domain.vo.AdminArticleDetail;
import com.theblastbeast.domain.vo.AdminArticleStatus;
import com.theblastbeast.repository.AuditLogRepository;
import com.theblastbeast.service.ScheduledPublishingService;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;

@DisplayName("Redacción: flujo borrador, revisión, programación y publicación")
class EditorialWorkflowIT extends AbstractIntegrationTest {

    private static final String EDITOR_EMAIL = "redactor@theblastbeast.com";
    private static final String EDITOR_PASSWORD = "Redactor2026!";
    private static final String OTHER_EMAIL = "otro-redactor@theblastbeast.com";
    private static final String OTHER_PASSWORD = "OtroRedactor2026!";

    @Autowired
    private AuditLogRepository auditLogRepository;

    @Autowired
    private ScheduledPublishingService scheduledPublishingService;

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
    @DisplayName("flujo borrador -> revisión -> publicado con permisos y auditoría")
    void flujoRevision() {
        String adminToken = loginAsAdmin();
        String editorToken = login(EDITOR_EMAIL, EDITOR_PASSWORD);
        String otherToken = login(OTHER_EMAIL, OTHER_PASSWORD);

        AdminArticleDetail draft = createArticle(editorToken, "Crónica lista");
        String base = "/api/v1/admin/articles/" + draft.getId();

        // Sin portada no se envía a revisión.
        ResponseEntity<ProblemDetail> notReady = postProblem(editorToken, base + "/submit-review");
        assertThat(notReady.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(notReady.getBody().getProperties()).containsEntry("code", "ART-005");

        uploadCover(editorToken, draft.getId());

        // Otro redactor no puede enviar el artículo ajeno.
        assertForbidden(postProblem(otherToken, base + "/submit-review"));

        ResponseEntity<AdminArticleDetail> submitted = post(editorToken, base + "/submit-review");
        assertThat(submitted.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(submitted.getBody().getStatus()).isEqualTo(AdminArticleStatus.IN_REVIEW);
        assertThat(submitted.getBody().getSubmittedAt()).isNotNull();
        assertThat(submitted.getBody().getPreviewActive()).isFalse();

        // Mientras está en revisión, el redactor no puede editar ni reenviar.
        ResponseEntity<ProblemDetail> editInReview = rest.exchange(
                base,
                HttpMethod.PUT,
                new HttpEntity<>(readyRequest("Cambio no permitido"), jsonHeaders(editorToken)),
                ProblemDetail.class);
        assertForbidden(editInReview);
        ResponseEntity<ProblemDetail> resubmit = postProblem(editorToken, base + "/submit-review");
        assertThat(resubmit.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(resubmit.getBody().getProperties()).containsEntry("code", "ART-006");

        // El redactor no programa, devuelve, cancela ni publica.
        assertForbidden(postProblem(editorToken, base + "/publish"));
        assertForbidden(postProblem(editorToken, base + "/return-to-draft"));
        assertForbidden(schedule(editorToken, base, OffsetDateTime.now().plusHours(2),
                ProblemDetail.class));
        assertForbidden(rest.exchange(base + "/schedule", HttpMethod.DELETE,
                new HttpEntity<>(jsonHeaders(editorToken)), ProblemDetail.class));

        // El administrador la devuelve a borrador y el redactor puede editar de nuevo.
        ResponseEntity<AdminArticleDetail> returned = post(adminToken, base + "/return-to-draft");
        assertThat(returned.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(returned.getBody().getStatus()).isEqualTo(AdminArticleStatus.DRAFT);
        assertThat(returned.getBody().getScheduledAt()).isNull();
        ResponseEntity<ProblemDetail> returnAgain = postProblem(adminToken, base + "/return-to-draft");
        assertThat(returnAgain.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(returnAgain.getBody().getProperties()).containsEntry("code", "ART-006");

        // Vuelve a enviarse y el administrador publica.
        assertThat(post(editorToken, base + "/submit-review").getStatusCode())
                .isEqualTo(HttpStatus.OK);
        ResponseEntity<AdminArticleDetail> published = post(adminToken, base + "/publish");
        assertThat(published.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(published.getBody().getStatus()).isEqualTo(AdminArticleStatus.PUBLISHED);
        assertThat(published.getBody().getScheduledAt()).isNull();

        // Acciones auditadas con el actor correcto.
        List<AuditLog> logs = auditLogRepository.findAll();
        List<String> actions = logs.stream()
                .filter(log -> "article".equals(log.getEntityType())
                        && draft.getId().equals(log.getEntityId()))
                .map(AuditLog::getAction)
                .toList();
        assertThat(actions).contains("article.create", "article.cover.upload",
                "article.submit_review", "article.return_to_draft", "article.publish");
        AuditLog publishEntry = logs.stream()
                .filter(log -> "article.publish".equals(log.getAction()))
                .findFirst()
                .orElseThrow();
        assertThat(publishEntry.getActorId()).isEqualTo(admin.getId());
        assertThat(publishEntry.getActorName()).isEqualTo(admin.getDisplayName());
        assertThat(publishEntry.getSummary()).contains("Crónica lista");
    }

    @Test
    @DisplayName("programar, cancelar y publicar automáticamente los artículos vencidos")
    void programacionYPublicacionAutomatica() {
        String adminToken = loginAsAdmin();
        String editorToken = login(EDITOR_EMAIL, EDITOR_PASSWORD);

        AdminArticleDetail article = createArticle(editorToken, "Programado a futuro");
        uploadCover(editorToken, article.getId());
        String base = "/api/v1/admin/articles/" + article.getId();

        // Fecha pasada inválida. El redactor no puede programar.
        ResponseEntity<ProblemDetail> past = schedule(adminToken, base,
                OffsetDateTime.now().minusMinutes(5), ProblemDetail.class);
        assertThat(past.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(past.getBody().getProperties()).containsEntry("code", "ART-007");
        assertForbidden(schedule(editorToken, base, OffsetDateTime.now().plusHours(1),
                ProblemDetail.class));

        // Sin portada no se programa.
        AdminArticleDetail noCover = createArticle(editorToken, "Sin portada para programar");
        ResponseEntity<ProblemDetail> notReady = schedule(adminToken,
                "/api/v1/admin/articles/" + noCover.getId(), OffsetDateTime.now().plusHours(1),
                ProblemDetail.class);
        assertThat(notReady.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(notReady.getBody().getProperties()).containsEntry("code", "ART-005");

        OffsetDateTime future = OffsetDateTime.now().plusHours(2).withNano(0);
        ResponseEntity<AdminArticleDetail> scheduled = schedule(adminToken, base, future,
                AdminArticleDetail.class);
        assertThat(scheduled.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(scheduled.getBody().getStatus()).isEqualTo(AdminArticleStatus.IN_REVIEW);
        assertThat(scheduled.getBody().getScheduledAt()).isNotNull();
        assertThat(scheduled.getBody().getSubmittedAt()).isNotNull();
        assertThat(scheduled.getBody().getScheduledAt().toInstant())
                .isEqualTo(future.toInstant());

        // Cancelar mantiene en revisión y limpia la fecha.
        ResponseEntity<AdminArticleDetail> cancelled = rest.exchange(
                base + "/schedule", HttpMethod.DELETE,
                new HttpEntity<>(jsonHeaders(adminToken)), AdminArticleDetail.class);
        assertThat(cancelled.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(cancelled.getBody().getStatus()).isEqualTo(AdminArticleStatus.IN_REVIEW);
        assertThat(cancelled.getBody().getScheduledAt()).isNull();

        ResponseEntity<ProblemDetail> cancelAgain = rest.exchange(
                base + "/schedule", HttpMethod.DELETE,
                new HttpEntity<>(jsonHeaders(adminToken)), ProblemDetail.class);
        assertThat(cancelAgain.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(cancelAgain.getBody().getProperties()).containsEntry("code", "ART-006");

        // Reprogramar y forzar que la fecha ya venció.
        assertThat(schedule(adminToken, base, future, AdminArticleDetail.class).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        OffsetDateTime expected = OffsetDateTime.now().minusMinutes(5).withNano(0);
        jdbcTemplate.update("update articles set scheduled_at = ? where id = ?",
                expected, article.getId());
        Article due = articleRepository.findById(article.getId()).orElseThrow();
        assertThat(due.getStatus()).isEqualTo(ArticleStatus.IN_REVIEW);

        // Un artículo programado más adelante no se publica en la misma pasada.
        AdminArticleDetail later = createArticle(editorToken, "Programado más tarde");
        uploadCover(editorToken, later.getId());
        String laterBase = "/api/v1/admin/articles/" + later.getId();
        assertThat(schedule(adminToken, laterBase, OffsetDateTime.now().plusDays(1).withNano(0),
                AdminArticleDetail.class).getStatusCode()).isEqualTo(HttpStatus.OK);

        int publishedCount = scheduledPublishingService.publishDue();
        assertThat(publishedCount).isEqualTo(1);

        Article published = articleRepository.findById(article.getId()).orElseThrow();
        assertThat(published.getStatus()).isEqualTo(ArticleStatus.PUBLISHED);
        assertThat(published.getScheduledAt()).isNull();
        assertThat(published.getPublishedAt().toInstant())
                .isEqualTo(due.getScheduledAt().toInstant());

        Article stillScheduled = articleRepository.findById(later.getId()).orElseThrow();
        assertThat(stillScheduled.getStatus()).isEqualTo(ArticleStatus.IN_REVIEW);
        assertThat(stillScheduled.getScheduledAt()).isNotNull();

        AuditLog scheduledAudit = auditLogRepository.findAll().stream()
                .filter(log -> "article.publish_scheduled".equals(log.getAction())
                        && article.getId().equals(log.getEntityId()))
                .findFirst()
                .orElseThrow();
        assertThat(scheduledAudit.getActorId()).isNull();
        assertThat(scheduledAudit.getActorName()).isEqualTo("Sistema");
        assertThat(scheduledAudit.getSummary()).contains("Programado a futuro");

        // El administrador puede publicar directamente un artículo programado.
        ResponseEntity<AdminArticleDetail> direct = post(adminToken, laterBase + "/publish");
        assertThat(direct.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(direct.getBody().getStatus()).isEqualTo(AdminArticleStatus.PUBLISHED);
        assertThat(direct.getBody().getScheduledAt()).isNull();

        // No se programa lo ya publicado.
        ResponseEntity<ProblemDetail> publishedSchedule = schedule(adminToken, laterBase,
                OffsetDateTime.now().plusDays(2), ProblemDetail.class);
        assertThat(publishedSchedule.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(publishedSchedule.getBody().getProperties()).containsEntry("code", "ART-006");

        // Archivar limpia la programación y bloquea reprogramar.
        AdminArticleDetail toArchive = createArticle(adminToken, "Para archivar");
        uploadCover(adminToken, toArchive.getId());
        String archiveBase = "/api/v1/admin/articles/" + toArchive.getId();
        assertThat(schedule(adminToken, archiveBase, OffsetDateTime.now().plusHours(1),
                AdminArticleDetail.class).getStatusCode()).isEqualTo(HttpStatus.OK);
        ResponseEntity<AdminArticleDetail> archived = post(adminToken, archiveBase + "/archive");
        assertThat(archived.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(archived.getBody().getStatus()).isEqualTo(AdminArticleStatus.ARCHIVED);
        assertThat(archived.getBody().getScheduledAt()).isNull();
        ResponseEntity<ProblemDetail> archivedSchedule = schedule(adminToken, archiveBase,
                OffsetDateTime.now().plusHours(2), ProblemDetail.class);
        assertThat(archivedSchedule.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(archivedSchedule.getBody().getProperties()).containsEntry("code", "ART-006");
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

    private <T> ResponseEntity<T> schedule(String token, String base, OffsetDateTime at,
            Class<T> type) {
        return rest.exchange(
                base + "/schedule",
                HttpMethod.POST,
                new HttpEntity<>(Map.of("scheduledAt", at.toString()), jsonHeaders(token)),
                type);
    }

    private ResponseEntity<AdminArticleDetail> post(String token, String url) {
        return rest.exchange(url, HttpMethod.POST, new HttpEntity<>(jsonHeaders(token)),
                AdminArticleDetail.class);
    }

    private ResponseEntity<ProblemDetail> postProblem(String token, String url) {
        return rest.exchange(url, HttpMethod.POST, new HttpEntity<>(jsonHeaders(token)),
                ProblemDetail.class);
    }

    private void assertForbidden(ResponseEntity<ProblemDetail> response) {
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().getProperties()).containsEntry("code", "AUTH-003");
    }
}
