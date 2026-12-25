package com.theblastbeast.security;

import static org.assertj.core.api.Assertions.assertThat;

import com.theblastbeast.domain.entity.Role;
import com.theblastbeast.domain.entity.User;
import com.theblastbeast.properties.AuthProperties;
import com.theblastbeast.properties.TwoFactorProperties;
import java.time.Duration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("JwtService")
class JwtServiceTest {

    private static final AuthProperties AUTH = new AuthProperties(
            "clave-de-pruebas-con-mas-de-32-caracteres",
            Duration.ofMinutes(15),
            Duration.ofDays(30),
            "bb_refresh",
            false,
            null,
            Duration.ofMinutes(15),
            5,
            20);

    private static final TwoFactorProperties TWO_FACTOR = new TwoFactorProperties(
            "clave-de-pruebas-para-dos-factores-32-caracteres", Duration.ofMinutes(5), 10);

    private JwtService jwtService;
    private User user;

    @BeforeEach
    void setUp() {
        jwtService = new JwtService(AUTH, TWO_FACTOR);
        user = new User();
        user.setId(7L);
        user.setEmail("redaccion@theblastbeast.com");
        user.setDisplayName("Redacción");
        user.setRole(Role.ADMIN);
    }

    @Test
    @DisplayName("el access token lleva purpose=access y se puede validar")
    void accessToken() {
        String token = jwtService.generateAccessToken(user);

        assertThat(jwtService.accessTokenTtlSeconds()).isEqualTo(900);
        assertThat(jwtService.parse(token)).hasValueSatisfying(principal -> {
            assertThat(principal.id()).isEqualTo(7L);
            assertThat(principal.email()).isEqualTo("redaccion@theblastbeast.com");
            assertThat(principal.displayName()).isEqualTo("Redacción");
            assertThat(principal.role()).isEqualTo(Role.ADMIN);
        });
    }

    @Test
    @DisplayName("el reto 2FA solo es válido como reto y nunca como access token")
    void retoDosFactores() {
        String token = jwtService.generateTwoFactorChallengeToken(user);

        assertThat(jwtService.twoFactorChallengeTtlSeconds()).isEqualTo(300);
        assertThat(jwtService.parseTwoFactorChallenge(token)).hasValueSatisfying(challenge -> {
            assertThat(challenge.userId()).isEqualTo(7L);
            assertThat(challenge.email()).isEqualTo("redaccion@theblastbeast.com");
        });
        assertThat(jwtService.parse(token)).isEmpty();
    }

    @Test
    @DisplayName("un access token no sirve como reto 2FA")
    void accessTokenNoSirveComoReto() {
        String accessToken = jwtService.generateAccessToken(user);

        assertThat(jwtService.parseTwoFactorChallenge(accessToken)).isEmpty();
    }

    @Test
    @DisplayName("rechaza tokens caducados o manipulados")
    void rechazaTokensInvalidos() {
        TwoFactorProperties expired = new TwoFactorProperties(
                "clave-de-pruebas-para-dos-factores-32-caracteres",
                Duration.ofSeconds(-60), 10);
        JwtService expiredJwt = new JwtService(AUTH, expired);
        String expiredChallenge = expiredJwt.generateTwoFactorChallengeToken(user);

        assertThat(expiredJwt.parseTwoFactorChallenge(expiredChallenge)).isEmpty();
        assertThat(jwtService.parseTwoFactorChallenge("no-es-un-jwt")).isEmpty();
        assertThat(jwtService.parse("no-es-un-jwt")).isEmpty();
        assertThat(jwtService.parseTwoFactorChallenge(null)).isEmpty();
    }
}
