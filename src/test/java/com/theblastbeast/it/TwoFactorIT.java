package com.theblastbeast.it;

import static org.assertj.core.api.Assertions.assertThat;

import com.theblastbeast.domain.entity.Role;
import com.theblastbeast.domain.entity.User;
import com.theblastbeast.domain.vo.AdminUser;
import com.theblastbeast.domain.vo.AdminUserPage;
import com.theblastbeast.domain.vo.AuthResponse;
import com.theblastbeast.domain.vo.LoginResponse;
import com.theblastbeast.domain.vo.TwoFactorRecoveryCodesResponse;
import com.theblastbeast.domain.vo.TwoFactorSetupResponse;
import com.theblastbeast.domain.vo.TwoFactorStatus;
import com.theblastbeast.security.TotpGenerator;
import com.theblastbeast.service.PasswordResetService;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;

@DisplayName("Autenticación en dos pasos")
class TwoFactorIT extends AbstractIntegrationTest {

    @Autowired
    private TotpGenerator totpGenerator;

    @Autowired
    private PasswordResetService passwordResetService;

    @BeforeEach
    void prepareAdmin() {
        seedAdmin();
    }

    @Test
    @DisplayName("setup guarda un secreto pendiente y enable activa 2FA con códigos de recuperación")
    void setupYEnable() {
        String token = loginAsAdmin();

        TwoFactorSetupResponse setup = setup(token, ADMIN_PASSWORD);
        assertThat(setup.getSecret()).matches("[A-Z2-7]{32}");
        assertThat(setup.getOtpauthUri())
                .startsWith("otpauth://totp/The%20Blast%20Beast:redaccion%40theblastbeast.com?secret="
                        + setup.getSecret())
                .contains("&issuer=The%20Blast%20Beast&algorithm=SHA1&digits=6&period=30");
        assertThat(setup.getQrDataUrl()).startsWith("data:image/png;base64,");

        TwoFactorStatus pending = status(token);
        assertThat(pending.getEnabled()).isFalse();
        assertThat(pending.getPendingSetup()).isTrue();
        assertThat(pending.getRecoveryCodesRemaining()).isZero();

        long step = currentStep();
        TwoFactorRecoveryCodesResponse enabled = enable(token, setup.getSecret(), step);
        assertThat(enabled.getRemaining()).isEqualTo(10);
        assertThat(enabled.getRecoveryCodes()).hasSize(10)
                .allMatch(code -> code.matches("[A-HJ-KM-NP-Z2-9]{5}-[A-HJ-KM-NP-Z2-9]{5}"));

        TwoFactorStatus active = status(token);
        assertThat(active.getEnabled()).isTrue();
        assertThat(active.getPendingSetup()).isFalse();
        assertThat(active.getRecoveryCodesRemaining()).isEqualTo(10);

        User stored = userRepository.findById(userRepository.findByEmailIgnoreCase(ADMIN_EMAIL)
                .orElseThrow().getId()).orElseThrow();
        assertThat(stored.isTotpEnabled()).isTrue();
        assertThat(stored.getTotpSecret()).isNotBlank().isNotEqualTo(setup.getSecret());
        assertThat(stored.getTotpLastUsedStep()).isEqualTo(step);
        assertThat(jdbcTemplate.queryForObject(
                "select count(*) from audit_log where action = 'two-factor.enable'", Integer.class))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("setup y enable validan contraseña, autenticación, estado y código")
    void setupValidaciones() {
        ResponseEntity<ProblemDetail> anonymous = rest.exchange(
                "/api/v1/auth/2fa/setup", HttpMethod.POST,
                new HttpEntity<>(Map.of("password", ADMIN_PASSWORD), jsonHeaders(null)),
                ProblemDetail.class);
        assertThat(anonymous.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        String token = loginAsAdmin();
        ResponseEntity<ProblemDetail> wrongPassword = rest.exchange(
                "/api/v1/auth/2fa/setup", HttpMethod.POST,
                new HttpEntity<>(Map.of("password", "no-es-la-clave"), jsonHeaders(token)),
                ProblemDetail.class);
        assertThat(wrongPassword.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(body(wrongPassword).getProperties()).containsEntry("code", "AUTH-007");

        ResponseEntity<ProblemDetail> enableWithoutSetup = rest.exchange(
                "/api/v1/auth/2fa/enable", HttpMethod.POST,
                new HttpEntity<>(Map.of("code", "123456"), jsonHeaders(token)),
                ProblemDetail.class);
        assertThat(enableWithoutSetup.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(body(enableWithoutSetup).getProperties()).containsEntry("code", "AUTH-014");

        TwoFactorSetupResponse setup = setup(token, ADMIN_PASSWORD);
        ResponseEntity<ProblemDetail> wrongCode = rest.exchange(
                "/api/v1/auth/2fa/enable", HttpMethod.POST,
                new HttpEntity<>(Map.of("code", "00000X"), jsonHeaders(token)),
                ProblemDetail.class);
        assertThat(wrongCode.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(body(wrongCode).getProperties()).containsEntry("code", "AUTH-011");

        enable(token, setup.getSecret(), currentStep());

        ResponseEntity<ProblemDetail> setupAgain = rest.exchange(
                "/api/v1/auth/2fa/setup", HttpMethod.POST,
                new HttpEntity<>(Map.of("password", ADMIN_PASSWORD), jsonHeaders(token)),
                ProblemDetail.class);
        assertThat(setupAgain.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(body(setupAgain).getProperties()).containsEntry("code", "AUTH-012");

        ResponseEntity<ProblemDetail> enableAgain = rest.exchange(
                "/api/v1/auth/2fa/enable", HttpMethod.POST,
                new HttpEntity<>(Map.of("code", "123456"), jsonHeaders(token)),
                ProblemDetail.class);
        assertThat(enableAgain.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(body(enableAgain).getProperties()).containsEntry("code", "AUTH-012");
    }

    @Test
    @DisplayName("login devuelve reto 2FA y login/2fa emite la sesión con TOTP")
    void loginEnDosPasosConTotp() {
        String token = loginAsAdmin();
        TwoFactorSetupResponse setup = setup(token, ADMIN_PASSWORD);
        long step = currentStep();
        enable(token, setup.getSecret(), step);

        ResponseEntity<LoginResponse> first = rest.postForEntity(
                "/api/v1/auth/login",
                Map.of("email", ADMIN_EMAIL, "password", ADMIN_PASSWORD),
                LoginResponse.class);
        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.OK);
        LoginResponse challenge = first.getBody();
        assertThat(challenge).isNotNull();
        assertThat(challenge.getTwoFactorRequired()).isTrue();
        assertThat(challenge.getChallengeToken()).isNotBlank();
        assertThat(challenge.getChallengeExpiresIn()).isPositive();
        assertThat(challenge.getAccessToken()).isNull();
        assertThat(challenge.getUser()).isNull();
        assertThat(first.getHeaders().getFirst(HttpHeaders.SET_COOKIE)).isNull();

        // El reto no sirve como access token.
        ResponseEntity<ProblemDetail> meWithChallenge = rest.exchange(
                "/api/v1/auth/me", HttpMethod.GET,
                new HttpEntity<>(jsonHeaders(challenge.getChallengeToken())),
                ProblemDetail.class);
        assertThat(meWithChallenge.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        String nextStepCode = totpGenerator.generateCode(setup.getSecret(), step + 1);
        ResponseEntity<AuthResponse> second = step2(challenge.getChallengeToken(), nextStepCode);
        assertThat(second.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(second.getBody()).isNotNull();
        assertThat(second.getBody().getAccessToken()).isNotBlank();
        assertThat(second.getBody().getUser().getEmail()).isEqualTo(ADMIN_EMAIL);
        String cookie = refreshCookie(second);
        assertThat(cookie).startsWith("bb_refresh=");

        ResponseEntity<com.theblastbeast.domain.vo.AuthUser> me = rest.exchange(
                "/api/v1/auth/me", HttpMethod.GET,
                new HttpEntity<>(jsonHeaders(second.getBody().getAccessToken())),
                com.theblastbeast.domain.vo.AuthUser.class);
        assertThat(me.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(me.getBody().getEmail()).isEqualTo(ADMIN_EMAIL);

        // Un access token tampoco sirve como reto de 2FA.
        ResponseEntity<ProblemDetail> challengeWithAccess = rest.postForEntity(
                "/api/v1/auth/login/2fa",
                Map.of("challengeToken", second.getBody().getAccessToken(),
                        "code", nextStepCode),
                ProblemDetail.class);
        assertThat(challengeWithAccess.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(body(challengeWithAccess).getProperties()).containsEntry("code", "AUTH-010");
    }

    @Test
    @DisplayName("el código de recuperación usado se rechaza y otro código válido sigue funcionando")
    void codigoDeRecuperacionUnSoloUso() {
        String token = loginAsAdmin();
        TwoFactorSetupResponse setup = setup(token, ADMIN_PASSWORD);
        TwoFactorRecoveryCodesResponse enabled = enable(token, setup.getSecret(), currentStep());
        String firstCode = enabled.getRecoveryCodes().get(0);

        LoginResponse firstChallenge = challenge();
        ResponseEntity<AuthResponse> first = step2(firstChallenge.getChallengeToken(),
                firstCode.toLowerCase(Locale.ROOT));
        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.OK);
        String accessToken = first.getBody().getAccessToken();
        assertThat(status(accessToken).getRecoveryCodesRemaining()).isEqualTo(9);

        LoginResponse secondChallenge = challenge();
        ResponseEntity<ProblemDetail> reuse = step2ForProblem(
                secondChallenge.getChallengeToken(), firstCode);
        assertThat(reuse.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(body(reuse).getProperties()).containsEntry("code", "AUTH-011");

        LoginResponse thirdChallenge = challenge();
        ResponseEntity<AuthResponse> withSecondCode = step2(thirdChallenge.getChallengeToken(),
                enabled.getRecoveryCodes().get(1));
        assertThat(withSecondCode.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(status(withSecondCode.getBody().getAccessToken()).getRecoveryCodesRemaining())
                .isEqualTo(8);
    }

    @Test
    @DisplayName("login/2fa limita intentos en un bucket separado que el paso 1 no reinicia")
    void rateLimitDosFactores() {
        String token = loginAsAdmin();
        TwoFactorSetupResponse setup = setup(token, ADMIN_PASSWORD);
        TwoFactorRecoveryCodesResponse enabled = enable(token, setup.getSecret(), currentStep());

        for (int attempt = 0; attempt < 2; attempt++) {
            LoginResponse challenge = challenge();
            ResponseEntity<ProblemDetail> failed = step2ForProblem(
                    challenge.getChallengeToken(), "CODIGO-MAL");
            assertThat(failed.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(body(failed).getProperties()).containsEntry("code", "AUTH-011");
        }

        // El paso 1 vuelve a ser correcto, pero no debe limpiar el bucket de 2FA.
        LoginResponse thirdChallenge = challenge();
        ResponseEntity<ProblemDetail> thirdFailure = step2ForProblem(
                thirdChallenge.getChallengeToken(), "CODIGO-MAL");
        assertThat(thirdFailure.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        LoginResponse blockedChallenge = challenge();
        ResponseEntity<ProblemDetail> blocked = step2ForProblem(
                blockedChallenge.getChallengeToken(), enabled.getRecoveryCodes().get(0));
        assertThat(blocked.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(blocked.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isNotBlank();
        assertThat(body(blocked).getProperties()).containsEntry("code", "AUTH-009");
    }

    @Test
    @DisplayName("login/2fa rechaza retos inválidos y cuentas desactivadas después del reto")
    void loginDosFactoresValidaciones() {
        ResponseEntity<ProblemDetail> invalid = step2ForProblem("reto-invalido", "123456");
        assertThat(invalid.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(body(invalid).getProperties()).containsEntry("code", "AUTH-010");

        seedUser("editor@theblastbeast.com", "Editor2026!", Role.EDITOR);
        String editorToken = login("editor@theblastbeast.com", "Editor2026!");
        TwoFactorSetupResponse setup = setup(editorToken, "Editor2026!");
        TwoFactorRecoveryCodesResponse enabled = enable(editorToken, setup.getSecret(), currentStep());
        LoginResponse editorChallenge = challenge("editor@theblastbeast.com", "Editor2026!");

        String adminToken = loginAsAdmin();
        User editor = userRepository.findByEmailIgnoreCase("editor@theblastbeast.com").orElseThrow();
        ResponseEntity<AdminUser> disabled = rest.exchange(
                "/api/v1/admin/users/" + editor.getId(), HttpMethod.PUT,
                new HttpEntity<>(Map.of(
                        "email", editor.getEmail(),
                        "displayName", editor.getDisplayName(),
                        "status", "DISABLED"), jsonHeaders(adminToken)),
                AdminUser.class);
        assertThat(disabled.getStatusCode()).isEqualTo(HttpStatus.OK);

        ResponseEntity<ProblemDetail> disabledResponse = step2ForProblem(
                editorChallenge.getChallengeToken(), enabled.getRecoveryCodes().get(0));
        assertThat(disabledResponse.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(body(disabledResponse).getProperties()).containsEntry("code", "AUTH-006");
    }

    @Test
    @DisplayName("disable exige contraseña y código, limpia 2FA y permite volver a entrar sin código")
    void disable() {
        String token = loginAsAdmin();
        TwoFactorSetupResponse setup = setup(token, ADMIN_PASSWORD);
        long step = currentStep();
        enable(token, setup.getSecret(), step);

        ResponseEntity<ProblemDetail> wrongPassword = rest.exchange(
                "/api/v1/auth/2fa/disable", HttpMethod.POST,
                new HttpEntity<>(Map.of("password", "no-es-la-clave", "code", "CODIGO-MAL"),
                        jsonHeaders(token)),
                ProblemDetail.class);
        assertThat(wrongPassword.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(body(wrongPassword).getProperties()).containsEntry("code", "AUTH-007");

        ResponseEntity<ProblemDetail> wrongCode = rest.exchange(
                "/api/v1/auth/2fa/disable", HttpMethod.POST,
                new HttpEntity<>(Map.of("password", ADMIN_PASSWORD, "code", "CODIGO-MAL"),
                        jsonHeaders(token)),
                ProblemDetail.class);
        assertThat(wrongCode.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(body(wrongCode).getProperties()).containsEntry("code", "AUTH-011");

        ResponseEntity<Void> disabled = rest.exchange(
                "/api/v1/auth/2fa/disable", HttpMethod.POST,
                new HttpEntity<>(Map.of("password", ADMIN_PASSWORD,
                        "code", totpGenerator.generateCode(setup.getSecret(), step + 1)),
                        jsonHeaders(token)),
                Void.class);
        assertThat(disabled.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);

        TwoFactorStatus afterDisable = status(token);
        assertThat(afterDisable.getEnabled()).isFalse();
        assertThat(afterDisable.getPendingSetup()).isFalse();
        assertThat(afterDisable.getRecoveryCodesRemaining()).isZero();

        ResponseEntity<LoginResponse> login = rest.postForEntity(
                "/api/v1/auth/login",
                Map.of("email", ADMIN_EMAIL, "password", ADMIN_PASSWORD),
                LoginResponse.class);
        assertThat(login.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(login.getBody().getTwoFactorRequired()).isFalse();
        assertThat(login.getBody().getAccessToken()).isNotBlank();
        assertThat(login.getHeaders().getFirst(HttpHeaders.SET_COOKIE)).contains("bb_refresh=");

        ResponseEntity<ProblemDetail> disableAgain = rest.exchange(
                "/api/v1/auth/2fa/disable", HttpMethod.POST,
                new HttpEntity<>(Map.of("password", ADMIN_PASSWORD, "code", "123456"),
                        jsonHeaders(token)),
                ProblemDetail.class);
        assertThat(disableAgain.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(body(disableAgain).getProperties()).containsEntry("code", "AUTH-013");
    }

    @Test
    @DisplayName("regenerar códigos invalida los anteriores y disable acepta un código de recuperación")
    void regenerarCodigosYDisableConRecuperacion() {
        String token = loginAsAdmin();
        TwoFactorSetupResponse setup = setup(token, ADMIN_PASSWORD);
        long step = currentStep();
        TwoFactorRecoveryCodesResponse original = enable(token, setup.getSecret(), step);

        ResponseEntity<ProblemDetail> wrongCode = rest.exchange(
                "/api/v1/auth/2fa/recovery-codes", HttpMethod.POST,
                new HttpEntity<>(Map.of("password", ADMIN_PASSWORD, "code", "CODIGO-MAL"),
                        jsonHeaders(token)),
                ProblemDetail.class);
        assertThat(wrongCode.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(body(wrongCode).getProperties()).containsEntry("code", "AUTH-011");

        ResponseEntity<TwoFactorRecoveryCodesResponse> regenerated = rest.exchange(
                "/api/v1/auth/2fa/recovery-codes", HttpMethod.POST,
                new HttpEntity<>(Map.of("password", ADMIN_PASSWORD,
                        "code", totpGenerator.generateCode(setup.getSecret(), step + 1)),
                        jsonHeaders(token)),
                TwoFactorRecoveryCodesResponse.class);
        assertThat(regenerated.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(regenerated.getBody().getRecoveryCodes()).hasSize(10)
                .doesNotContainAnyElementsOf(original.getRecoveryCodes());
        assertThat(status(token).getRecoveryCodesRemaining()).isEqualTo(10);

        LoginResponse challenge = challenge();
        ResponseEntity<ProblemDetail> oldCode = step2ForProblem(
                challenge.getChallengeToken(), original.getRecoveryCodes().get(0));
        assertThat(oldCode.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(body(oldCode).getProperties()).containsEntry("code", "AUTH-011");

        LoginResponse challenge2 = challenge();
        ResponseEntity<AuthResponse> withNewCode = step2(
                challenge2.getChallengeToken(), regenerated.getBody().getRecoveryCodes().get(0));
        assertThat(withNewCode.getStatusCode()).isEqualTo(HttpStatus.OK);
        String accessToken = withNewCode.getBody().getAccessToken();
        assertThat(status(accessToken).getRecoveryCodesRemaining()).isEqualTo(9);

        ResponseEntity<Void> disabled = rest.exchange(
                "/api/v1/auth/2fa/disable", HttpMethod.POST,
                new HttpEntity<>(Map.of("password", ADMIN_PASSWORD,
                        "code", regenerated.getBody().getRecoveryCodes().get(1)),
                        jsonHeaders(accessToken)),
                Void.class);
        assertThat(disabled.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);

        ResponseEntity<LoginResponse> direct = rest.postForEntity(
                "/api/v1/auth/login",
                Map.of("email", ADMIN_EMAIL, "password", ADMIN_PASSWORD),
                LoginResponse.class);
        assertThat(direct.getBody().getTwoFactorRequired()).isFalse();
    }

    @Test
    @DisplayName("el administrador restablece 2FA de un editor, es idempotente y queda auditado")
    void resetAdminDeDosFactores() {
        User editor = seedUser("editor@theblastbeast.com", "Editor2026!", Role.EDITOR);
        String editorToken = login("editor@theblastbeast.com", "Editor2026!");
        TwoFactorSetupResponse setup = setup(editorToken, "Editor2026!");
        enable(editorToken, setup.getSecret(), currentStep());

        String adminToken = loginAsAdmin();
        AdminUserPage before = listUsers(adminToken, editor.getEmail());
        assertThat(before.getContent()).singleElement()
                .satisfies(item -> assertThat(item.getTwoFactorEnabled()).isTrue());

        assertThat(resetTwoFactor(adminToken, editor.getId()).getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(listUsers(adminToken, editor.getEmail()).getContent())
                .singleElement()
                .satisfies(item -> assertThat(item.getTwoFactorEnabled()).isFalse());
        assertThat(jdbcTemplate.queryForObject(
                "select count(*) from user_recovery_codes where user_id = ?",
                Integer.class, editor.getId())).isZero();
        User reloaded = userRepository.findById(editor.getId()).orElseThrow();
        assertThat(reloaded.isTotpEnabled()).isFalse();
        assertThat(reloaded.getTotpSecret()).isNull();

        // Idempotente.
        assertThat(resetTwoFactor(adminToken, editor.getId()).getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);

        // El editor vuelve a iniciar sesión sin segundo paso.
        ResponseEntity<LoginResponse> login = rest.postForEntity(
                "/api/v1/auth/login",
                Map.of("email", "editor@theblastbeast.com", "password", "Editor2026!"),
                LoginResponse.class);
        assertThat(login.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(login.getBody().getTwoFactorRequired()).isFalse();

        // No puede auto-restablecerse ni un editor usar el endpoint.
        Long adminId = userRepository.findByEmailIgnoreCase(ADMIN_EMAIL).orElseThrow().getId();
        ResponseEntity<ProblemDetail> self = resetTwoFactorForProblem(adminToken, adminId);
        assertThat(self.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(body(self).getProperties()).containsEntry("code", "USER-003");

        ResponseEntity<ProblemDetail> notFound = resetTwoFactorForProblem(adminToken, 999_999L);
        assertThat(notFound.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

        String freshEditorToken = login("editor@theblastbeast.com", "Editor2026!");
        ResponseEntity<ProblemDetail> forbidden = resetTwoFactorForProblem(freshEditorToken, adminId);
        assertThat(forbidden.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        assertThat(jdbcTemplate.queryForObject(
                "select count(*) from audit_log where action = 'user.two-factor.reset'",
                Integer.class)).isEqualTo(2);
    }

    @Test
    @DisplayName("el reset de emergencia de contraseña limpia también 2FA")
    void resetPasswordLimpiaDosFactores() {
        String token = loginAsAdmin();
        TwoFactorSetupResponse setup = setup(token, ADMIN_PASSWORD);
        enable(token, setup.getSecret(), currentStep());

        boolean reset = passwordResetService.reset(ADMIN_EMAIL, "NuevaClave2026!");

        assertThat(reset).isTrue();
        ResponseEntity<LoginResponse> login = rest.postForEntity(
                "/api/v1/auth/login",
                Map.of("email", ADMIN_EMAIL, "password", "NuevaClave2026!"),
                LoginResponse.class);
        assertThat(login.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(login.getBody().getTwoFactorRequired()).isFalse();
        assertThat(login.getBody().getAccessToken()).isNotBlank();

        User admin = userRepository.findByEmailIgnoreCase(ADMIN_EMAIL).orElseThrow();
        assertThat(admin.isTotpEnabled()).isFalse();
        assertThat(admin.getTotpSecret()).isNull();
        assertThat(jdbcTemplate.queryForObject(
                "select count(*) from user_recovery_codes where user_id = ?",
                Integer.class, admin.getId())).isZero();
    }

    private long currentStep() {
        return totpGenerator.currentStep(Instant.now());
    }

    private TwoFactorSetupResponse setup(String token, String password) {
        ResponseEntity<TwoFactorSetupResponse> response = rest.exchange(
                "/api/v1/auth/2fa/setup", HttpMethod.POST,
                new HttpEntity<>(Map.of("password", password), jsonHeaders(token)),
                TwoFactorSetupResponse.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isNotNull();
        return response.getBody();
    }

    private TwoFactorRecoveryCodesResponse enable(String token, String secret, long step) {
        ResponseEntity<TwoFactorRecoveryCodesResponse> response = rest.exchange(
                "/api/v1/auth/2fa/enable", HttpMethod.POST,
                new HttpEntity<>(Map.of("code", totpGenerator.generateCode(secret, step)),
                        jsonHeaders(token)),
                TwoFactorRecoveryCodesResponse.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isNotNull();
        return response.getBody();
    }

    private TwoFactorStatus status(String token) {
        ResponseEntity<TwoFactorStatus> response = rest.exchange(
                "/api/v1/auth/2fa", HttpMethod.GET,
                new HttpEntity<>(jsonHeaders(token)),
                TwoFactorStatus.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        return response.getBody();
    }

    private LoginResponse challenge() {
        return challenge(ADMIN_EMAIL, ADMIN_PASSWORD);
    }

    private LoginResponse challenge(String email, String password) {
        ResponseEntity<LoginResponse> response = rest.postForEntity(
                "/api/v1/auth/login",
                Map.of("email", email, "password", password),
                LoginResponse.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().getTwoFactorRequired()).isTrue();
        assertThat(response.getBody().getChallengeToken()).isNotBlank();
        return response.getBody();
    }

    private ResponseEntity<AuthResponse> step2(String challengeToken, String code) {
        return rest.postForEntity(
                "/api/v1/auth/login/2fa",
                Map.of("challengeToken", challengeToken, "code", code),
                AuthResponse.class);
    }

    private ResponseEntity<ProblemDetail> step2ForProblem(String challengeToken, String code) {
        return rest.postForEntity(
                "/api/v1/auth/login/2fa",
                Map.of("challengeToken", challengeToken, "code", code),
                ProblemDetail.class);
    }

    private AdminUserPage listUsers(String token, String query) {
        ResponseEntity<AdminUserPage> response = rest.exchange(
                "/api/v1/admin/users?q=" + query, HttpMethod.GET,
                new HttpEntity<>(jsonHeaders(token)),
                AdminUserPage.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        return response.getBody();
    }

    private ResponseEntity<Void> resetTwoFactor(String token, Long userId) {
        return rest.exchange(
                "/api/v1/admin/users/" + userId + "/two-factor/reset", HttpMethod.POST,
                new HttpEntity<>(jsonHeaders(token)),
                Void.class);
    }

    private ResponseEntity<ProblemDetail> resetTwoFactorForProblem(String token, Long userId) {
        return rest.exchange(
                "/api/v1/admin/users/" + userId + "/two-factor/reset", HttpMethod.POST,
                new HttpEntity<>(jsonHeaders(token)),
                ProblemDetail.class);
    }

    private ProblemDetail body(ResponseEntity<ProblemDetail> response) {
        assertThat(response.getBody()).isNotNull();
        return response.getBody();
    }
}
