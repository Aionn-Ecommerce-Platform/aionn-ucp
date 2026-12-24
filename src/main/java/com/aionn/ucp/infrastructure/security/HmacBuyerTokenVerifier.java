package com.aionn.ucp.infrastructure.security;

import com.aionn.ucp.infrastructure.config.UcpBuyerTokenProperties;
import com.aionn.ucp.infrastructure.integration.aionn.AionnCommerceClient.AuthUser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Verifies storefront buyer access tokens (HMAC-signed JWTs from the identity service) locally,
 * with the same secret and issuer the gateway uses. In the microservice deployment downstream
 * services trust gateway-relayed identity headers rather than the JWT itself, so the commerce
 * service cannot resolve a raw buyer token for the UCP Adapter.
 */
@Slf4j
@Component
public class HmacBuyerTokenVerifier {

    private static final Map<String, String> ALGORITHMS = Map.of(
            "HS256", "HmacSHA256", "HS384", "HmacSHA384", "HS512", "HmacSHA512");

    private final byte[] secret;
    private final String issuer;
    private final Clock clock;
    private final ObjectMapper mapper = new ObjectMapper();

    public HmacBuyerTokenVerifier(UcpBuyerTokenProperties properties, Clock clock) {
        String s = properties != null ? properties.secret() : null;
        this.secret = s == null || s.isBlank() ? null : s.getBytes(StandardCharsets.UTF_8);
        this.issuer = properties != null ? properties.issuer() : null;
        this.clock = clock != null ? clock : Clock.systemUTC();
    }

    public boolean isEnabled() {
        return secret != null;
    }

    /** Returns the buyer for a valid {@code Bearer <jwt>} header, or empty when it does not verify. */
    public Optional<AuthUser> verify(String authorization) {
        if (secret == null || authorization == null || !authorization.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return Optional.empty();
        }
        String[] parts = authorization.substring(7).trim().split("\\.");
        if (parts.length != 3) {
            return Optional.empty();
        }
        try {
            JsonNode header = mapper.readTree(Base64.getUrlDecoder().decode(parts[0]));
            String jcaAlg = ALGORITHMS.get(header.path("alg").asText());
            if (jcaAlg == null) {
                return Optional.empty();
            }
            Mac mac = Mac.getInstance(jcaAlg);
            mac.init(new SecretKeySpec(secret, jcaAlg));
            byte[] expected = mac.doFinal((parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII));
            if (!MessageDigest.isEqual(expected, Base64.getUrlDecoder().decode(parts[2]))) {
                return Optional.empty();
            }
            JsonNode claims = mapper.readTree(Base64.getUrlDecoder().decode(parts[1]));
            long now = clock.instant().getEpochSecond();
            if (issuer != null && !issuer.isBlank() && !issuer.equals(claims.path("iss").asText())) {
                return Optional.empty();
            }
            if (!claims.path("exp").isNumber() || claims.path("exp").asLong() <= now) {
                return Optional.empty();
            }
            if (claims.path("nbf").isNumber() && claims.path("nbf").asLong() > now) {
                return Optional.empty();
            }
            String subject = claims.path("sub").asText("");
            if (subject.isBlank()) {
                return Optional.empty();
            }
            List<String> roles = new ArrayList<>();
            JsonNode rawRoles = claims.path("roles");
            if (rawRoles.isArray()) {
                rawRoles.forEach(r -> roles.add(authority(r.asText())));
            } else if (rawRoles.isTextual()) {
                for (String r : rawRoles.asText().split(",")) {
                    if (!r.isBlank()) {
                        roles.add(authority(r.trim()));
                    }
                }
            }
            return Optional.of(new AuthUser(subject, roles));
        } catch (Exception ex) {
            log.debug("Buyer token rejected: {}", ex.getMessage());
            return Optional.empty();
        }
    }

    private static String authority(String role) {
        return role.startsWith("ROLE_") ? role : "ROLE_" + role;
    }
}
