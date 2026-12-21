package com.theblastbeast.it;

import static org.assertj.core.api.Assertions.assertThat;

import com.theblastbeast.domain.entity.Band;
import com.theblastbeast.domain.entity.Category;
import com.theblastbeast.domain.entity.Role;
import com.theblastbeast.domain.entity.Tag;
import com.theblastbeast.domain.entity.User;
import com.theblastbeast.domain.vo.AdminArticleDetail;
import com.theblastbeast.domain.vo.AdminArticlePage;
import com.theblastbeast.domain.vo.ArticleRevisionResponse;
import com.theblastbeast.domain.vo.MarkdownPreviewResponse;
import com.theblastbeast.domain.vo.MediaUpdateRequest;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;

@DisplayName("Redacción: permisos del rol EDITOR")
class EditorRoleIT extends AbstractIntegrationTest {

    private static final String EDITOR_EMAIL = "redactor@theblastbeast.com";
    private static final String EDITOR_PASSWORD = "Redactor2026!";
    private static final String EDITOR_NAME = "Redactor de Prueba";

    private User admin;
    private User editor;
    private Category noticias;
    private Band metallica;
    private Tag gira;

    @BeforeEach
    void seedData() {
        admin = seedAdmin();
        editor = seedUser(EDITOR_EMAIL, EDITOR_PASSWORD, Role.EDITOR);
        editor.setDisplayName(EDITOR_NAME);
        editor = userRepository.saveAndFlush(editor);
        noticias = seedCategory("noticias", "Noticias");
        metallica = seedBand("metallica", "Metallica");
        gira = seedTag("gira", "Gira");
    }

    @Test
    @DisplayName("el redactor solo ve sus propios artículos en el listado y el detalle")
    void soloVeSusPropiosArticulos() {
        String adminToken = loginAsAdmin();
        String editorToken = login(EDITOR_EMAIL, EDITOR_PASSWORD);

        AdminArticleDetail adminArticle = createArticle(adminToken, "Noticia de administración");
        AdminArticleDetail editorArticle = createArticle(editorToken, "Borrador del redactor");
        assertThat(editorArticle.getAuthorName()).isEqualTo(EDITOR_NAME);
        assertThat(editorArticle.getStatus().name()).isEqualTo("DRAFT");

        ResponseEntity<AdminArticlePage> editorList = listArticles(editorToken, "");
        assertThat(editorList.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(editorList.getBody().getTotalElements()).isEqualTo(1);
        assertThat(editorList.getBody().getContent())
                .extracting("id")
                .containsExactly(editorArticle.getId());

        assertThat(listArticles(editorToken, "?q=administraci").getBody().getContent()).isEmpty();

        ResponseEntity<AdminArticlePage> adminList = listArticles(adminToken, "");
        assertThat(adminList.getBody().getTotalElements()).isEqualTo(2);
        assertThat(adminList.getBody().getContent())
                .extracting("id")
                .containsExactlyInAnyOrder(adminArticle.getId(), editorArticle.getId());

        // Detalle y revisiones: los suyos sí, los ajenos no.
        assertThat(getArticle(editorToken, editorArticle.getId()).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertForbidden(rest.exchange(
                "/api/v1/admin/articles/" + adminArticle.getId(),
                HttpMethod.GET, new HttpEntity<>(jsonHeaders(editorToken)),
                ProblemDetail.class));
        assertForbidden(rest.exchange(
                "/api/v1/admin/articles/" + adminArticle.getId() + "/revisions",
                HttpMethod.GET, new HttpEntity<>(jsonHeaders(editorToken)),
                ProblemDetail.class));
        assertThat(rest.exchange(
                "/api/v1/admin/articles/" + editorArticle.getId() + "/revisions",
                HttpMethod.GET, new HttpEntity<>(jsonHeaders(editorToken)),
                new ParameterizedTypeReference<List<ArticleRevisionResponse>>() {})
                .getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    @DisplayName("el redactor edita su borrador con portada, revisiones y previsualización")
    void editaBorradorPropio() {
        String adminToken = loginAsAdmin();
        String editorToken = login(EDITOR_EMAIL, EDITOR_PASSWORD);
        AdminArticleDetail adminArticle = createArticle(adminToken, "Noticia de administración");
        AdminArticleDetail editorArticle = createArticle(editorToken, "Borrador del redactor");

        ResponseEntity<AdminArticleDetail> updated = rest.exchange(
                "/api/v1/admin/articles/" + editorArticle.getId(),
                HttpMethod.PUT,
                new HttpEntity<>(validRequest("Borrador actualizado"), jsonHeaders(editorToken)),
                AdminArticleDetail.class);
        assertThat(updated.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(updated.getBody().getTitle()).isEqualTo("Borrador actualizado");

        assertThat(uploadCover(editorToken, editorArticle.getId()).getStatusCode())
                .isEqualTo(HttpStatus.OK);

        MediaUpdateRequest coverRequest = new MediaUpdateRequest();
        coverRequest.setAltText("Portada del redactor");
        coverRequest.setCredit("Foto: Redacción");
        ResponseEntity<AdminArticleDetail> coverUpdated = rest.exchange(
                "/api/v1/admin/articles/" + editorArticle.getId() + "/cover",
                HttpMethod.PATCH,
                new HttpEntity<>(coverRequest, jsonHeaders(editorToken)),
                AdminArticleDetail.class);
        assertThat(coverUpdated.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(coverUpdated.getBody().getCover().getAltText())
                .isEqualTo("Portada del redactor");

        ResponseEntity<List<ArticleRevisionResponse>> revisions = rest.exchange(
                "/api/v1/admin/articles/" + editorArticle.getId() + "/revisions",
                HttpMethod.GET,
                new HttpEntity<>(jsonHeaders(editorToken)),
                new ParameterizedTypeReference<>() {});
        assertThat(revisions.getBody()).hasSize(2);

        ArticleRevisionResponse original = revisions.getBody().stream()
                .filter(revision -> revision.getTitle().equals("Borrador del redactor"))
                .findFirst()
                .orElseThrow();
        ResponseEntity<AdminArticleDetail> restored = rest.exchange(
                "/api/v1/admin/articles/" + editorArticle.getId()
                        + "/revisions/" + original.getId() + "/restore",
                HttpMethod.POST,
                new HttpEntity<>(jsonHeaders(editorToken)),
                AdminArticleDetail.class);
        assertThat(restored.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(restored.getBody().getTitle()).isEqualTo("Borrador del redactor");

        ResponseEntity<MarkdownPreviewResponse> preview = rest.exchange(
                "/api/v1/admin/articles/preview",
                HttpMethod.POST,
                new HttpEntity<>(Map.of("bodyMd", "## Hola\n\nTexto"), jsonHeaders(editorToken)),
                MarkdownPreviewResponse.class);
        assertThat(preview.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(preview.getBody().getBodyHtml()).contains("<h2>Hola</h2>");

        // No puede tocar el artículo de administración ni su portada.
        assertForbidden(rest.exchange(
                "/api/v1/admin/articles/" + adminArticle.getId(),
                HttpMethod.PUT,
                new HttpEntity<>(validRequest("Intento ajeno"), jsonHeaders(editorToken)),
                ProblemDetail.class));
        assertForbidden(uploadCoverForbidden(editorToken, adminArticle.getId()));
        assertForbidden(rest.exchange(
                "/api/v1/admin/articles/" + adminArticle.getId() + "/cover",
                HttpMethod.DELETE,
                new HttpEntity<>(jsonHeaders(editorToken)),
                ProblemDetail.class));
    }

    @Test
    @DisplayName("el redactor no publica, despublica, archiva, elimina ni difunde")
    void sinAccionesEditoriales() {
        String adminToken = loginAsAdmin();
        String editorToken = login(EDITOR_EMAIL, EDITOR_PASSWORD);
        AdminArticleDetail article = createArticle(editorToken, "Borrador listo del redactor");
        assertThat(uploadCover(editorToken, article.getId()).getStatusCode())
                .isEqualTo(HttpStatus.OK);

        String base = "/api/v1/admin/articles/" + article.getId();
        assertForbidden(postForbidden(editorToken, base + "/publish"));
        assertForbidden(postForbidden(editorToken, base + "/unpublish"));
        assertForbidden(postForbidden(editorToken, base + "/archive"));
        assertForbidden(postForbidden(editorToken, base + "/social-summary"));
        assertForbidden(rest.exchange(
                base,
                HttpMethod.DELETE,
                new HttpEntity<>(jsonHeaders(editorToken)),
                ProblemDetail.class));

        // Sigue siendo un borrador y se puede consultar.
        assertThat(getArticle(editorToken, article.getId()).getBody().getStatus().name())
                .isEqualTo("DRAFT");

        // El administrador publica el artículo del redactor.
        ResponseEntity<AdminArticleDetail> published = post(adminToken, base + "/publish");
        assertThat(published.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(published.getBody().getStatus().name()).isEqualTo("PUBLISHED");

        // El redactor lo sigue viendo pero en solo lectura.
        assertThat(getArticle(editorToken, article.getId()).getBody().getStatus().name())
                .isEqualTo("PUBLISHED");
        assertThat(listArticles(editorToken, "").getBody().getContent())
                .extracting("id")
                .containsExactly(article.getId());
        assertForbidden(rest.exchange(
                base,
                HttpMethod.PUT,
                new HttpEntity<>(validRequest("Intento sobre publicado"), jsonHeaders(editorToken)),
                ProblemDetail.class));
        assertForbidden(uploadCoverForbidden(editorToken, article.getId()));

        // Al despublicarlo vuelve a ser editable para su autor.
        assertThat(post(adminToken, base + "/unpublish").getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(rest.exchange(
                base,
                HttpMethod.PUT,
                new HttpEntity<>(validRequest("Borrador reabierto"), jsonHeaders(editorToken)),
                AdminArticleDetail.class).getStatusCode()).isEqualTo(HttpStatus.OK);

        // Archivado: solo lectura.
        assertThat(post(adminToken, base + "/archive").getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertForbidden(rest.exchange(
                base,
                HttpMethod.PUT,
                new HttpEntity<>(validRequest("Intento sobre archivado"), jsonHeaders(editorToken)),
                ProblemDetail.class));
        assertThat(getArticle(editorToken, article.getId()).getStatusCode())
                .isEqualTo(HttpStatus.OK);
    }

    @Test
    @DisplayName("el administrador ve y gestiona los artículos de cualquier redactor")
    void administradorGestionaTodo() {
        String adminToken = loginAsAdmin();
        String editorToken = login(EDITOR_EMAIL, EDITOR_PASSWORD);
        AdminArticleDetail article = createArticle(editorToken, "Borrador del redactor");
        String base = "/api/v1/admin/articles/" + article.getId();

        ResponseEntity<AdminArticleDetail> updated = rest.exchange(
                base,
                HttpMethod.PUT,
                new HttpEntity<>(validRequest("Editado por administración"),
                        jsonHeaders(adminToken)),
                AdminArticleDetail.class);
        assertThat(updated.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(updated.getBody().getAuthorName()).isEqualTo(EDITOR_NAME);

        assertThat(uploadCover(adminToken, article.getId()).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(post(adminToken, base + "/publish").getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(post(adminToken, base + "/social-summary").getStatusCode())
                .isEqualTo(HttpStatus.OK);

        ResponseEntity<List<ArticleRevisionResponse>> revisions = rest.exchange(
                base + "/revisions",
                HttpMethod.GET,
                new HttpEntity<>(jsonHeaders(adminToken)),
                new ParameterizedTypeReference<>() {});
        assertThat(revisions.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(revisions.getBody()).isNotEmpty();

        ResponseEntity<Void> deleted = rest.exchange(
                base,
                HttpMethod.DELETE,
                new HttpEntity<>(jsonHeaders(adminToken)),
                Void.class);
        assertThat(deleted.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
    }

    private AdminArticleDetail createArticle(String token, String title) {
        ResponseEntity<AdminArticleDetail> response = rest.exchange(
                "/api/v1/admin/articles",
                HttpMethod.POST,
                new HttpEntity<>(validRequest(title), jsonHeaders(token)),
                AdminArticleDetail.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(response.getBody()).isNotNull();
        return response.getBody();
    }

    private Map<String, Object> validRequest(String title) {
        Map<String, Object> request = new HashMap<>();
        request.put("title", title);
        request.put("excerpt", "Entradilla de " + title);
        request.put("bodyMd", "## " + title + "\n\nContenido de la noticia.");
        request.put("categoryId", noticias.getId());
        request.put("bandNames", List.of(metallica.getName()));
        request.put("tagNames", List.of(gira.getName()));
        return request;
    }

    private ResponseEntity<AdminArticlePage> listArticles(String token, String query) {
        return rest.exchange(
                "/api/v1/admin/articles" + query,
                HttpMethod.GET,
                new HttpEntity<>(jsonHeaders(token)),
                AdminArticlePage.class);
    }

    private ResponseEntity<AdminArticleDetail> getArticle(String token, Long id) {
        return rest.exchange(
                "/api/v1/admin/articles/" + id,
                HttpMethod.GET,
                new HttpEntity<>(jsonHeaders(token)),
                AdminArticleDetail.class);
    }

    private ResponseEntity<AdminArticleDetail> post(String token, String url) {
        return rest.exchange(url, HttpMethod.POST, new HttpEntity<>(jsonHeaders(token)),
                AdminArticleDetail.class);
    }

    private ResponseEntity<ProblemDetail> postForbidden(String token, String url) {
        return rest.exchange(url, HttpMethod.POST, new HttpEntity<>(jsonHeaders(token)),
                ProblemDetail.class);
    }

    private ResponseEntity<ProblemDetail> uploadCoverForbidden(String token, Long articleId) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        headers.setContentType(MediaType.MULTIPART_FORM_DATA);
        return rest.exchange(
                "/api/v1/admin/articles/" + articleId + "/cover",
                HttpMethod.PUT,
                new HttpEntity<>(multipartCover(
                        png(640, 360), "image/png", "portada.png", "Portada", "Foto"), headers),
                ProblemDetail.class);
    }

    private void assertForbidden(ResponseEntity<ProblemDetail> response) {
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().getProperties()).containsEntry("code", "AUTH-003");
    }
}
