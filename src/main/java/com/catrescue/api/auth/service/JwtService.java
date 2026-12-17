package com.catrescue.api.auth.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/**
 * Signs and checks the login token (a JWT, HS256). The token's {@code sub} is the user id; the server only trusts a
 * user id that comes out of a token whose signature and expiry check out.
 *
 * <p>The key comes from {@code CAT_RESCUE_JWT_SECRET} (at least 32 bytes). Without one, a random key is made at
 * startup, so tokens stop working whenever the server restarts and everyone has to log in again.
 */
@Service
public class JwtService {

    private static final Logger log = LoggerFactory.getLogger(JwtService.class);
    private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder B64D = Base64.getUrlDecoder();
    private static final String HEADER = B64.encodeToString("{\"alg\":\"HS256\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8));
    private static final String ISSUER = "cat-rescue";

    private final ObjectMapper json = new ObjectMapper();
    private final byte[] key;
    private final Duration ttl;
    private final Clock clock;

    @Autowired
    public JwtService(
            @Value("${cat-rescue.auth.jwt-secret:}") String secret,
            @Value("${cat-rescue.auth.jwt-ttl-hours:168}") long ttlHours
    ) {
        this(secret, Duration.ofHours(ttlHours), Clock.systemUTC());
    }

    JwtService(String secret, Duration ttl, Clock clock) {
        byte[] k = secret == null ? new byte[0] : secret.trim().getBytes(StandardCharsets.UTF_8);
        if (k.length < 32) {
            if (k.length > 0) {
                log.warn("CAT_RESCUE_JWT_SECRET is shorter than 32 bytes; using a random key instead");
            } else {
                log.warn("CAT_RESCUE_JWT_SECRET is not set; using a random key, so logins end when the server restarts");
            }
            k = new byte[32];
            new SecureRandom().nextBytes(k);
        }
        this.key = k;
        this.ttl = ttl;
        this.clock = clock;
    }

    public record Issued(String token, Instant expiresAt) {
    }

    public Issued issue(long userId, String email) {
        Instant now = clock.instant();
        Instant exp = now.plus(ttl);
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("iss", ISSUER);
        claims.put("sub", Long.toString(userId));
        claims.put("email", email);
        claims.put("iat", now.getEpochSecond());
        claims.put("exp", exp.getEpochSecond());
        try {
            String payload = B64.encodeToString(json.writeValueAsBytes(claims));
            String signingInput = HEADER + "." + payload;
            return new Issued(signingInput + "." + B64.encodeToString(sign(signingInput)), exp);
        } catch (Exception e) {
            throw new IllegalStateException("could not sign token", e);
        }
    }

    /** The user id in a valid, unexpired token signed with our key; empty for anything else. */
    public Optional<Long> verify(String token) {
        if (token == null) {
            return Optional.empty();
        }
        String[] parts = token.trim().split("\\.", -1);
        if (parts.length != 3) {
            return Optional.empty();
        }
        try {
            JsonNode header = json.readTree(B64D.decode(parts[0]));
            if (!"HS256".equals(header.path("alg").asText())) {
                return Optional.empty();  // refuses "none" and any other algorithm
            }
            byte[] expected = sign(parts[0] + "." + parts[1]);
            if (!MessageDigest.isEqual(expected, B64D.decode(parts[2]))) {
                return Optional.empty();
            }
            JsonNode claims = json.readTree(B64D.decode(parts[1]));
            if (!ISSUER.equals(claims.path("iss").asText())) {
                return Optional.empty();
            }
            if (!claims.path("exp").canConvertToLong() || clock.instant().getEpochSecond() >= claims.path("exp").asLong()) {
                return Optional.empty();
            }
            String sub = claims.path("sub").asText("");
            if (!sub.matches("^[1-9]\\d{0,18}$")) {
                return Optional.empty();
            }
            return Optional.of(Long.parseLong(sub));
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    /** The user id from an {@code Authorization: Bearer <jwt>} header, or 401. */
    public long requireUserId(String authorizationHeader) {
        String raw = authorizationHeader == null ? "" : authorizationHeader.trim();
        if (!raw.regionMatches(true, 0, "Bearer ", 0, 7)) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Please log in again.");
        }
        return verify(raw.substring(7)).orElseThrow(
                () -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Login expired or invalid. Please log in again."));
    }

    /** 401 without a valid token, 403 when the token belongs to someone other than {@code userId}. */
    public void requireSelf(String authorizationHeader, long userId) {
        if (requireUserId(authorizationHeader) != userId) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "This account belongs to another user.");
        }
    }

    private byte[] sign(String input) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        return mac.doFinal(input.getBytes(StandardCharsets.UTF_8));
    }
}
