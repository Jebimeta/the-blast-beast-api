package com.theblastbeast.security;

import com.theblastbeast.domain.entity.User;
import com.theblastbeast.properties.AuthProperties;
import com.theblastbeast.properties.TwoFactorProperties;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.Optional;
import javax.crypto.SecretKey;
import org.springframework.stereotype.Component;

@Component
public class JwtService {

    private static final String PURPOSE_CLAIM = "purpose";
    private static final String PURPOSE_ACCESS = "access";
    private static final String PURPOSE_TWO_FACTOR = "2fa";

    private final AuthProperties properties;
    private final TwoFactorProperties twoFactorProperties;
    private final SecretKey key;

    public JwtService(AuthProperties properties, TwoFactorProperties twoFactorProperties) {
        this.properties = properties;
        this.twoFactorProperties = twoFactorProperties;
        this.key = Keys.hmacShaKeyFor(properties.secret().getBytes(StandardCharsets.UTF_8));
    }

    public String generateAccessToken(User user) {
        Instant now = Instant.now();
        return Jwts.builder()
                .subject(String.valueOf(user.getId()))
                .claim("email", user.getEmail())
                .claim("name", user.getDisplayName())
                .claim("role", user.getRole().name())
                .claim(PURPOSE_CLAIM, PURPOSE_ACCESS)
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plus(properties.accessTokenTtl())))
                .signWith(key)
                .compact();
    }

    public long accessTokenTtlSeconds() {
        return properties.accessTokenTtl().toSeconds();
    }

    public String generateTwoFactorChallengeToken(User user) {
        Instant now = Instant.now();
        return Jwts.builder()
                .subject(String.valueOf(user.getId()))
                .claim("email", user.getEmail())
                .claim(PURPOSE_CLAIM, PURPOSE_TWO_FACTOR)
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plus(twoFactorProperties.challengeTtl())))
                .signWith(key)
                .compact();
    }

    public long twoFactorChallengeTtlSeconds() {
        return twoFactorProperties.challengeTtl().toSeconds();
    }

    public Optional<UserPrincipal> parse(String token) {
        try {
            Claims claims = parseClaims(token);
            if (!PURPOSE_ACCESS.equals(claims.get(PURPOSE_CLAIM, String.class))) {
                return Optional.empty();
            }
            return Optional.of(new UserPrincipal(
                    Long.valueOf(claims.getSubject()),
                    claims.get("email", String.class),
                    claims.get("name", String.class),
                    com.theblastbeast.domain.entity.Role.valueOf(claims.get("role", String.class))));
        } catch (JwtException | IllegalArgumentException exception) {
            return Optional.empty();
        }
    }

    public Optional<TwoFactorChallenge> parseTwoFactorChallenge(String token) {
        try {
            Claims claims = parseClaims(token);
            if (!PURPOSE_TWO_FACTOR.equals(claims.get(PURPOSE_CLAIM, String.class))) {
                return Optional.empty();
            }
            String email = claims.get("email", String.class);
            if (email == null || email.isBlank()) {
                return Optional.empty();
            }
            return Optional.of(new TwoFactorChallenge(
                    Long.valueOf(claims.getSubject()), email));
        } catch (JwtException | IllegalArgumentException exception) {
            return Optional.empty();
        }
    }

    private Claims parseClaims(String token) {
        return Jwts.parser()
                .verifyWith(key)
                .build()
                .parseSignedClaims(token)
                .getPayload();
    }

    public record TwoFactorChallenge(Long userId, String email) {
    }
}
