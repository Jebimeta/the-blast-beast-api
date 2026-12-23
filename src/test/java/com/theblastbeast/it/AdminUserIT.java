package com.theblastbeast.it;

import static org.assertj.core.api.Assertions.assertThat;

import com.theblastbeast.domain.entity.ArticleStatus;
import com.theblastbeast.domain.entity.Role;
import com.theblastbeast.domain.entity.User;
import com.theblastbeast.domain.entity.UserStatus;
import com.theblastbeast.domain.vo.AdminInvitation;
import com.theblastbeast.domain.vo.AdminUser;
import com.theblastbeast.domain.vo.AdminUserPage;
import com.theblastbeast.domain.vo.AuthResponse;
import com.theblastbeast.domain.vo.InvitationCreatedResponse;
import com.theblastbeast.domain.vo.InvitationDelivery;
import com.theblastbeast.domain.vo.InvitationInfo;
import java.time.OffsetDateTime;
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
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;

@DisplayName("Redacción: perfiles, roles e invitaciones")
class AdminUserIT extends AbstractIntegrationTest {

    private static final String EDITOR_EMAIL = "redactor@theblastbeast.com";
    private static final String EDITOR_PASSWORD = "Redactor2026!";

    private User admin;

    @BeforeEach
    void seedData() {
        admin = seedAdmin();
    }

    @Test
    @DisplayName("el administrador invita a un redactor, este acepta y luego se filtra y actualiza")
    void invitaAceptaFiltraYActualiza() {
        String token = loginAsAdmin();

        ResponseEntity<InvitationCreatedResponse> created = invite(token,
                "  Redactor Nuevo  ", "REDACTOR@TheBlastBeast.com");
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        InvitationCreatedResponse body = created.getBody();
        assertThat(body).isNotNull();
        assertThat(body.getDelivery()).isEqualTo(InvitationDelivery.MANUAL);
        assertThat(body.getInvitationUrl())
                .startsWith("https://theblastbeast.test/admin/invitar/");
        AdminInvitation invitation = body.getInvitation();
        assertThat(invitation.getId()).isNotNull();
        assertThat(invitation.getEmail()).isEqualTo(EDITOR_EMAIL);
        assertThat(invitation.getDisplayName()).isEqualTo("Redactor Nuevo");
        assertThat(invitation.getCreatedByName()).isEqualTo("Redacción Blast Beast");
        assertThat(invitation.getExpiresAt()).isAfter(OffsetDateTime.now());

        ResponseEntity<List<AdminInvitation>> pending = listInvitations(token);
        assertThat(pending.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(pending.getBody()).extracting("email").containsExactly(EDITOR_EMAIL);

        String rawToken = invitationToken(body.getInvitationUrl());
        ResponseEntity<InvitationInfo> info = rest.getForEntity(
                "/api/v1/auth/invitations/" + rawToken, InvitationInfo.class);
        assertThat(info.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(info.getBody()).isNotNull();
        assertThat(info.getBody().getEmail()).isEqualTo(EDITOR_EMAIL);
        assertThat(info.getBody().getDisplayName()).isEqualTo("Redactor Nuevo");

        ResponseEntity<ProblemDetail> shortPassword = acceptProblem(rawToken, "corta");
        assertThat(shortPassword.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(shortPassword.getBody().getProperties()).containsEntry("code", "GEN-001");

        ResponseEntity<AuthResponse> accepted = rest.postForEntity(
                "/api/v1/auth/invitations/accept",
                Map.of("token", rawToken, "password", EDITOR_PASSWORD),
                AuthResponse.class);
        assertThat(accepted.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(accepted.getBody()).isNotNull();
        assertThat(accepted.getBody().getAccessToken()).isNotBlank();
        assertThat(accepted.getBody().getUser().getRole().name()).isEqualTo("EDITOR");
        assertThat(accepted.getBody().getUser().getEmail()).isEqualTo(EDITOR_EMAIL);
        refreshCookie(accepted);

        assertThat(listInvitations(token).getBody()).isEmpty();

        ResponseEntity<ProblemDetail> reuse = acceptProblem(rawToken, "OtraClaveSegura2026!");
        assertThat(reuse.getStatusCode()).isEqualTo(HttpStatus.GONE);
        assertThat(reuse.getBody().getProperties()).containsEntry("code", "INV-003");

        User editor = userRepository.findByEmailIgnoreCase(EDITOR_EMAIL).orElseThrow();
        assertThat(editor.getRole()).isEqualTo(Role.EDITOR);
        assertThat(editor.getStatus()).isEqualTo(UserStatus.ACTIVE);
        assertThat(loginResponse(EDITOR_EMAIL, EDITOR_PASSWORD).getStatusCode())
                .isEqualTo(HttpStatus.OK);

        ResponseEntity<AdminUserPage> filtered = list(token,
                "?role=EDITOR&status=ACTIVE&q=nuevo");
        assertThat(filtered.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(filtered.getBody().getTotalElements()).isEqualTo(1);
        assertThat(filtered.getBody().getContent().get(0).getId()).isEqualTo(editor.getId());

        ResponseEntity<AdminUserPage> admins = list(token, "?role=ADMIN");
        assertThat(admins.getBody().getContent())
                .extracting("email")
                .containsExactly(ADMIN_EMAIL);

        ResponseEntity<AdminUser> updated = rest.exchange(
                "/api/v1/admin/users/" + editor.getId(),
                HttpMethod.PUT,
                new HttpEntity<>(Map.of(
                        "displayName", "Redactor Renombrado",
                        "email", "renombrado@theblastbeast.com",
                        "status", "ACTIVE"), jsonHeaders(token)),
                AdminUser.class);
        assertThat(updated.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(updated.getBody().getDisplayName()).isEqualTo("Redactor Renombrado");
        assertThat(updated.getBody().getEmail()).isEqualTo("renombrado@theblastbeast.com");
        assertThat(updated.getBody().getRole().name()).isEqualTo("EDITOR");
    }

    @Test
    @DisplayName("la invitación valida datos, revoca enlaces anteriores y controla su caducidad")
    void validacionesYEstadosDeInvitacion() {
        String token = loginAsAdmin();

        ResponseEntity<ProblemDetail> existing = rest.exchange(
                "/api/v1/admin/users/invitations",
                HttpMethod.POST,
                new HttpEntity<>(Map.of(
                        "displayName", "Administrador Duplicado",
                        "email", ADMIN_EMAIL), jsonHeaders(token)),
                ProblemDetail.class);
        assertThat(existing.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(existing.getBody().getProperties()).containsEntry("code", "USER-002");

        ResponseEntity<ProblemDetail> badEmail = rest.exchange(
                "/api/v1/admin/users/invitations",
                HttpMethod.POST,
                new HttpEntity<>(Map.of(
                        "displayName", "Redactor Correo",
                        "email", "no-es-un-correo"), jsonHeaders(token)),
                ProblemDetail.class);
        assertThat(badEmail.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(badEmail.getBody().getProperties()).containsEntry("code", "GEN-001");

        ResponseEntity<ProblemDetail> shortName = rest.exchange(
                "/api/v1/admin/users/invitations",
                HttpMethod.POST,
                new HttpEntity<>(Map.of(
                        "displayName", "X",
                        "email", EDITOR_EMAIL), jsonHeaders(token)),
                ProblemDetail.class);
        assertThat(shortName.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        // Reinvitar al mismo correo revoca el enlace anterior.
        InvitationCreatedResponse first = invite(token, "Redactor Uno", EDITOR_EMAIL).getBody();
        InvitationCreatedResponse second = invite(token, "Redactor Dos", EDITOR_EMAIL).getBody();
        assertThat(second).isNotNull();
        String firstToken = invitationToken(first.getInvitationUrl());
        String secondToken = invitationToken(second.getInvitationUrl());

        ResponseEntity<ProblemDetail> closed = rest.getForEntity(
                "/api/v1/auth/invitations/" + firstToken, ProblemDetail.class);
        assertThat(closed.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(closed.getBody().getProperties()).containsEntry("code", "INV-004");

        assertThat(listInvitations(token).getBody())
                .extracting("id")
                .containsExactly(second.getInvitation().getId());

        // Revocar y comprobar que el enlace deja de servir.
        ResponseEntity<Void> revoked = rest.exchange(
                "/api/v1/admin/users/invitations/" + second.getInvitation().getId(),
                HttpMethod.DELETE,
                new HttpEntity<>(jsonHeaders(token)),
                Void.class);
        assertThat(revoked.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(listInvitations(token).getBody()).isEmpty();

        ResponseEntity<ProblemDetail> revokedInfo = rest.getForEntity(
                "/api/v1/auth/invitations/" + secondToken, ProblemDetail.class);
        assertThat(revokedInfo.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(revokedInfo.getBody().getProperties()).containsEntry("code", "INV-004");
        ResponseEntity<ProblemDetail> revokedAccept = acceptProblem(secondToken, EDITOR_PASSWORD);
        assertThat(revokedAccept.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(revokedAccept.getBody().getProperties()).containsEntry("code", "INV-004");

        ResponseEntity<ProblemDetail> missingRevoke = rest.exchange(
                "/api/v1/admin/users/invitations/999999",
                HttpMethod.DELETE,
                new HttpEntity<>(jsonHeaders(token)),
                ProblemDetail.class);
        assertThat(missingRevoke.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(missingRevoke.getBody().getProperties()).containsEntry("code", "INV-001");

        // Invitación caducada.
        InvitationCreatedResponse expiring = invite(token, "Redactor Tarde", EDITOR_EMAIL).getBody();
        assertThat(expiring).isNotNull();
        jdbcTemplate.update(
                "update user_invitations set expires_at = now() - interval '1 hour' where id = ?",
                expiring.getInvitation().getId());
        String expiredToken = invitationToken(expiring.getInvitationUrl());

        assertThat(listInvitations(token).getBody()).isEmpty();
        ResponseEntity<ProblemDetail> expiredInfo = rest.getForEntity(
                "/api/v1/auth/invitations/" + expiredToken, ProblemDetail.class);
        assertThat(expiredInfo.getStatusCode()).isEqualTo(HttpStatus.GONE);
        assertThat(expiredInfo.getBody().getProperties()).containsEntry("code", "INV-002");
        ResponseEntity<ProblemDetail> expiredAccept = acceptProblem(expiredToken, EDITOR_PASSWORD);
        assertThat(expiredAccept.getStatusCode()).isEqualTo(HttpStatus.GONE);
        assertThat(expiredAccept.getBody().getProperties()).containsEntry("code", "INV-002");

        // Token desconocido.
        ResponseEntity<ProblemDetail> unknown = rest.getForEntity(
                "/api/v1/auth/invitations/no-existe", ProblemDetail.class);
        assertThat(unknown.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(unknown.getBody().getProperties()).containsEntry("code", "INV-001");
        ResponseEntity<ProblemDetail> unknownAccept = acceptProblem("no-existe", EDITOR_PASSWORD);
        assertThat(unknownAccept.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(unknownAccept.getBody().getProperties()).containsEntry("code", "INV-001");
    }

    @Test
    @DisplayName("desactivar un redactor invalida su access token y su login al instante")
    void desactivarInvalidaSesion() {
        User editor = seedUser(EDITOR_EMAIL, EDITOR_PASSWORD, Role.EDITOR);
        String adminToken = loginAsAdmin();
        ResponseEntity<AuthResponse> editorLogin = loginResponse(EDITOR_EMAIL, EDITOR_PASSWORD);
        String editorToken = editorLogin.getBody().getAccessToken();
        String editorCookie = refreshCookie(editorLogin);

        // Antes de desactivar, el redactor entra al panel de artículos.
        assertThat(rest.exchange("/api/v1/admin/articles", HttpMethod.GET,
                new HttpEntity<>(jsonHeaders(editorToken)), String.class)
                .getStatusCode()).isEqualTo(HttpStatus.OK);

        ResponseEntity<AdminUser> disabled = rest.exchange(
                "/api/v1/admin/users/" + editor.getId(),
                HttpMethod.PUT,
                new HttpEntity<>(Map.of(
                        "displayName", "Redacción Blast Beast",
                        "email", EDITOR_EMAIL,
                        "status", "DISABLED"), jsonHeaders(adminToken)),
                AdminUser.class);
        assertThat(disabled.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(disabled.getBody().getStatus().name()).isEqualTo("DISABLED");

        ResponseEntity<ProblemDetail> withOldToken = rest.exchange(
                "/api/v1/admin/articles", HttpMethod.GET,
                new HttpEntity<>(jsonHeaders(editorToken)), ProblemDetail.class);
        assertThat(withOldToken.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(withOldToken.getBody().getProperties()).containsEntry("code", "AUTH-004");

        ResponseEntity<ProblemDetail> login = rest.postForEntity(
                "/api/v1/auth/login",
                Map.of("email", EDITOR_EMAIL, "password", EDITOR_PASSWORD),
                ProblemDetail.class);
        assertThat(login.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(login.getBody().getProperties()).containsEntry("code", "AUTH-006");

        ResponseEntity<ProblemDetail> refresh = rest.exchange(
                "/api/v1/auth/refresh",
                HttpMethod.POST,
                new HttpEntity<>(cookieHeaders(editorCookie)),
                ProblemDetail.class);
        assertThat(refresh.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        // Al reactivarlo puede volver a entrar.
        rest.exchange(
                "/api/v1/admin/users/" + editor.getId(),
                HttpMethod.PUT,
                new HttpEntity<>(Map.of(
                        "displayName", "Redacción Blast Beast",
                        "email", EDITOR_EMAIL,
                        "status", "ACTIVE"), jsonHeaders(adminToken)),
                AdminUser.class);
        assertThat(loginResponse(EDITOR_EMAIL, EDITOR_PASSWORD).getStatusCode())
                .isEqualTo(HttpStatus.OK);
    }

    @Test
    @DisplayName("restablecer la contraseña revoca las sesiones y exige la nueva")
    void restablecerContrasena() {
        User editor = seedUser(EDITOR_EMAIL, EDITOR_PASSWORD, Role.EDITOR);
        String adminToken = loginAsAdmin();
        ResponseEntity<AuthResponse> editorLogin = loginResponse(EDITOR_EMAIL, EDITOR_PASSWORD);
        String editorCookie = refreshCookie(editorLogin);

        ResponseEntity<Void> reset = rest.exchange(
                "/api/v1/admin/users/" + editor.getId() + "/password",
                HttpMethod.POST,
                new HttpEntity<>(Map.of("password", "NuevaClaveEditor2026!"),
                        jsonHeaders(adminToken)),
                Void.class);
        assertThat(reset.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);

        ResponseEntity<ProblemDetail> oldPassword = rest.postForEntity(
                "/api/v1/auth/login",
                Map.of("email", EDITOR_EMAIL, "password", EDITOR_PASSWORD),
                ProblemDetail.class);
        assertThat(oldPassword.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        assertThat(loginResponse(EDITOR_EMAIL, "NuevaClaveEditor2026!").getStatusCode())
                .isEqualTo(HttpStatus.OK);

        ResponseEntity<ProblemDetail> oldRefresh = rest.exchange(
                "/api/v1/auth/refresh",
                HttpMethod.POST,
                new HttpEntity<>(cookieHeaders(editorCookie)),
                ProblemDetail.class);
        assertThat(oldRefresh.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        ResponseEntity<ProblemDetail> shortPassword = rest.exchange(
                "/api/v1/admin/users/" + editor.getId() + "/password",
                HttpMethod.POST,
                new HttpEntity<>(Map.of("password", "corta"), jsonHeaders(adminToken)),
                ProblemDetail.class);
        assertThat(shortPassword.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(shortPassword.getBody().getProperties()).containsEntry("code", "GEN-001");
    }

    @Test
    @DisplayName("protege al administrador y a los perfiles con contenido")
    void guardasDeBorradoYDesactivacion() {
        String token = loginAsAdmin();
        User editor = seedUser(EDITOR_EMAIL, EDITOR_PASSWORD, Role.EDITOR);
        User otherAdmin = seedUser("otro-admin@theblastbeast.com", "Admin2026!Clave", Role.ADMIN);
        var noticias = seedCategory("noticias", "Noticias");
        seedArticle("noticia-del-redactor", "Noticia del redactor", noticias, editor,
                ArticleStatus.DRAFT, null);

        // No puede desactivarse ni eliminarse a sí mismo.
        ResponseEntity<ProblemDetail> selfDisable = rest.exchange(
                "/api/v1/admin/users/" + admin.getId(),
                HttpMethod.PUT,
                new HttpEntity<>(Map.of(
                        "displayName", admin.getDisplayName(),
                        "email", admin.getEmail(),
                        "status", "DISABLED"), jsonHeaders(token)),
                ProblemDetail.class);
        assertThat(selfDisable.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(selfDisable.getBody().getProperties()).containsEntry("code", "USER-003");

        ResponseEntity<ProblemDetail> selfDelete = rest.exchange(
                "/api/v1/admin/users/" + admin.getId(),
                HttpMethod.DELETE,
                new HttpEntity<>(jsonHeaders(token)),
                ProblemDetail.class);
        assertThat(selfDelete.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(selfDelete.getBody().getProperties()).containsEntry("code", "USER-003");

        // No puede eliminar a otro administrador.
        ResponseEntity<ProblemDetail> deleteAdmin = rest.exchange(
                "/api/v1/admin/users/" + otherAdmin.getId(),
                HttpMethod.DELETE,
                new HttpEntity<>(jsonHeaders(token)),
                ProblemDetail.class);
        assertThat(deleteAdmin.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(deleteAdmin.getBody().getProperties()).containsEntry("code", "USER-004");

        // No puede eliminar un redactor con artículos.
        ResponseEntity<ProblemDetail> deleteInUse = rest.exchange(
                "/api/v1/admin/users/" + editor.getId(),
                HttpMethod.DELETE,
                new HttpEntity<>(jsonHeaders(token)),
                ProblemDetail.class);
        assertThat(deleteInUse.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(deleteInUse.getBody().getProperties()).containsEntry("code", "USER-005");

        // Puede desactivar a otro administrador si queda alguno activo.
        ResponseEntity<AdminUser> disableAdmin = rest.exchange(
                "/api/v1/admin/users/" + otherAdmin.getId(),
                HttpMethod.PUT,
                new HttpEntity<>(Map.of(
                        "displayName", otherAdmin.getDisplayName(),
                        "email", otherAdmin.getEmail(),
                        "status", "DISABLED"), jsonHeaders(token)),
                AdminUser.class);
        assertThat(disableAdmin.getStatusCode()).isEqualTo(HttpStatus.OK);

        // Un perfil sin contenido se elimina y deja de existir.
        User empty = seedUser("vacio@theblastbeast.com", EDITOR_PASSWORD, Role.EDITOR);
        ResponseEntity<Void> deleted = rest.exchange(
                "/api/v1/admin/users/" + empty.getId(),
                HttpMethod.DELETE,
                new HttpEntity<>(jsonHeaders(token)),
                Void.class);
        assertThat(deleted.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);

        ResponseEntity<ProblemDetail> missing = rest.exchange(
                "/api/v1/admin/users/" + empty.getId(),
                HttpMethod.PUT,
                new HttpEntity<>(Map.of(
                        "displayName", "Fantasma",
                        "email", "fantasma@theblastbeast.com",
                        "status", "ACTIVE"), jsonHeaders(token)),
                ProblemDetail.class);
        assertThat(missing.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(missing.getBody().getProperties()).containsEntry("code", "USER-001");
    }

    @Test
    @DisplayName("un redactor recibe 403 en la gestión de perfiles, auditoría y resto del panel")
    void redactorSinAccesoAdministrativo() {
        seedUser(EDITOR_EMAIL, EDITOR_PASSWORD, Role.EDITOR);
        String token = login(EDITOR_EMAIL, EDITOR_PASSWORD);

        assertForbidden(token, HttpMethod.GET, "/api/v1/admin/users");
        assertForbidden(token, HttpMethod.GET, "/api/v1/admin/users/invitations");
        assertForbidden(token, HttpMethod.POST, "/api/v1/admin/users/invitations");
        assertForbidden(token, HttpMethod.DELETE, "/api/v1/admin/users/invitations/1");
        assertForbidden(token, HttpMethod.GET, "/api/v1/admin/audit");
        assertForbidden(token, HttpMethod.GET, "/api/v1/admin/releases");
        assertForbidden(token, HttpMethod.GET, "/api/v1/admin/bands");
        assertForbidden(token, HttpMethod.GET, "/api/v1/admin/tags");
        assertForbidden(token, HttpMethod.POST, "/api/v1/admin/bands");
        assertForbidden(token, HttpMethod.POST, "/api/v1/admin/tags");
        assertForbidden(token, HttpMethod.GET, "/api/v1/admin/press-contacts");
        assertForbidden(token, HttpMethod.GET, "/api/v1/admin/concerts");
        assertForbidden(token, HttpMethod.GET, "/api/v1/admin/concerts/sync-runs");
        assertForbidden(token, HttpMethod.POST, "/api/v1/admin/concerts/sync");
        assertForbidden(token, HttpMethod.POST, "/api/v1/admin/categories");

        // El catálogo de categorías y el resumen sí los necesita el panel del redactor.
        ResponseEntity<String> categories = rest.exchange(
                "/api/v1/admin/categories", HttpMethod.GET,
                new HttpEntity<>(jsonHeaders(token)), String.class);
        assertThat(categories.getStatusCode()).isEqualTo(HttpStatus.OK);

        ResponseEntity<String> dashboard = rest.exchange(
                "/api/v1/admin/dashboard", HttpMethod.GET,
                new HttpEntity<>(jsonHeaders(token)), String.class);
        assertThat(dashboard.getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    private ResponseEntity<InvitationCreatedResponse> invite(String token, String displayName,
            String email) {
        return rest.exchange(
                "/api/v1/admin/users/invitations",
                HttpMethod.POST,
                new HttpEntity<>(Map.of(
                        "displayName", displayName,
                        "email", email), jsonHeaders(token)),
                InvitationCreatedResponse.class);
    }

    private String invitationToken(String url) {
        String marker = "/admin/invitar/";
        return url.substring(url.indexOf(marker) + marker.length());
    }

    private ResponseEntity<ProblemDetail> acceptProblem(String token, String password) {
        return rest.postForEntity(
                "/api/v1/auth/invitations/accept",
                Map.of("token", token, "password", password),
                ProblemDetail.class);
    }

    private ResponseEntity<List<AdminInvitation>> listInvitations(String token) {
        return rest.exchange(
                "/api/v1/admin/users/invitations",
                HttpMethod.GET,
                new HttpEntity<>(jsonHeaders(token)),
                new ParameterizedTypeReference<>() {});
    }

    private ResponseEntity<AdminUserPage> list(String token, String query) {
        return rest.exchange(
                "/api/v1/admin/users" + query,
                HttpMethod.GET,
                new HttpEntity<>(jsonHeaders(token)),
                AdminUserPage.class);
    }

    private ResponseEntity<AuthResponse> loginResponse(String email, String password) {
        return rest.postForEntity(
                "/api/v1/auth/login",
                Map.of("email", email, "password", password),
                AuthResponse.class);
    }

    private void assertForbidden(String token, HttpMethod method, String url) {
        HttpHeaders headers = jsonHeaders(token);
        HttpEntity<Map<String, Object>> entity = method == HttpMethod.GET
                ? new HttpEntity<>(headers)
                : new HttpEntity<>(Map.of(), headers);
        ResponseEntity<ProblemDetail> response = rest.exchange(
                url, method, entity, ProblemDetail.class);
        assertThat(response.getStatusCode()).as(method + " " + url).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(response.getBody().getProperties()).containsEntry("code", "AUTH-003");
    }
}
