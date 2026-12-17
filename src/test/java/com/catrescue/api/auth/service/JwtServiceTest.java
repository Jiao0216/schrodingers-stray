package com.catrescue.api.auth.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

class JwtServiceTest {

    private static final String SECRET = "0123456789abcdef0123456789abcdef-test";
    private static final Instant NOW = Instant.parse("2026-12-16T12:00:00Z");

    private static JwtService at(Instant now) {
        return new JwtService(SECRET, Duration.ofHours(1), Clock.fixed(now, ZoneOffset.UTC));
    }

    @Test
    void issuedTokenVerifiesToItsUser() {
        JwtService jwt = at(NOW);
        JwtService.Issued t = jwt.issue(42, "a@b.c");
        assertEquals(Optional.of(42L), jwt.verify(t.token()));
        assertEquals(NOW.plusSeconds(3600), t.expiresAt());
        assertEquals(42L, jwt.requireUserId("Bearer " + t.token()));
    }

    @Test
    void expiredTokenIsRefused() {
        String token = at(NOW).issue(42, "a@b.c").token();
        assertTrue(at(NOW.plusSeconds(3600)).verify(token).isEmpty());
    }

    @Test
    void tokenFromAnotherKeyIsRefused() {
        String token = new JwtService("another-secret-another-secret-another", Duration.ofHours(1),
                Clock.fixed(NOW, ZoneOffset.UTC)).issue(42, "a@b.c").token();
        assertTrue(at(NOW).verify(token).isEmpty());
    }

    @Test
    void editedPayloadIsRefused() {
        JwtService jwt = at(NOW);
        String[] p = jwt.issue(42, "a@b.c").token().split("\\.");
        String forged = Base64.getUrlEncoder().withoutPadding().encodeToString(
                new String(Base64.getUrlDecoder().decode(p[1]), StandardCharsets.UTF_8)
                        .replace("\"sub\":\"42\"", "\"sub\":\"1\"").getBytes(StandardCharsets.UTF_8));
        assertTrue(jwt.verify(p[0] + "." + forged + "." + p[2]).isEmpty());
    }

    @Test
    void unsignedAndLegacyTokensAreRefused() {
        JwtService jwt = at(NOW);
        String[] p = jwt.issue(42, "a@b.c").token().split("\\.");
        String none = Base64.getUrlEncoder().withoutPadding()
                .encodeToString("{\"alg\":\"none\"}".getBytes(StandardCharsets.UTF_8));
        assertTrue(jwt.verify(none + "." + p[1] + ".").isEmpty());
        assertTrue(jwt.verify("cg_42_1700000000000").isEmpty());
        assertTrue(jwt.verify("42").isEmpty());
        assertTrue(jwt.verify(null).isEmpty());
    }

    @Test
    void requireSelfSays401WithoutTokenAnd403ForSomeoneElse() {
        JwtService jwt = at(NOW);
        String header = "Bearer " + jwt.issue(42, "a@b.c").token();
        jwt.requireSelf(header, 42);
        assertEquals(HttpStatus.FORBIDDEN,
                assertThrows(ResponseStatusException.class, () -> jwt.requireSelf(header, 7)).getStatusCode());
        assertEquals(HttpStatus.UNAUTHORIZED,
                assertThrows(ResponseStatusException.class, () -> jwt.requireSelf(null, 42)).getStatusCode());
        assertEquals(HttpStatus.UNAUTHORIZED,
                assertThrows(ResponseStatusException.class, () -> jwt.requireSelf("Bearer cg_42_1", 42)).getStatusCode());
    }
}
