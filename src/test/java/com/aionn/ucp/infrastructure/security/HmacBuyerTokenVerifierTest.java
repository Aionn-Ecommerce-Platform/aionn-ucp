package com.aionn.ucp.infrastructure.security;

import com.aionn.ucp.infrastructure.config.UcpBuyerTokenProperties;
import com.aionn.ucp.infrastructure.integration.aionn.AionnCommerceClient.AuthUser;
import org.junit.jupiter.api.Test;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;

class HmacBuyerTokenVerifierTest {

    private static final String SECRET = "local-jwt-secret-change-me-32bytes!";
    private static final Instant NOW = Instant.parse("2026-12-24T10:00:00Z");
    private final HmacBuyerTokenVerifier verifier = new HmacBuyerTokenVerifier(
            new UcpBuyerTokenProperties(SECRET, "aionn-identity"), Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    void acceptsValidTokenAndMapsRolesToAuthorities() {
        String jwt = sign(SECRET, claims("aionn-identity", NOW.getEpochSecond() + 600));
        AuthUser user = verifier.verify("Bearer " + jwt).orElseThrow();
        assertThat(user.userId()).isEqualTo("user-1");
        assertThat(user.roleSet()).containsExactly("ROLE_BUYER");
    }

    @Test
    void rejectsWrongSignatureIssuerOrExpiredTokens() {
        assertThat(verifier.verify("Bearer " + sign("another-secret-another-secret-123",
                claims("aionn-identity", NOW.getEpochSecond() + 600)))).isEmpty();
        assertThat(verifier.verify("Bearer " + sign(SECRET, claims("someone-else", NOW.getEpochSecond() + 600))))
                .isEmpty();
        assertThat(verifier.verify("Bearer " + sign(SECRET, claims("aionn-identity", NOW.getEpochSecond() - 1))))
                .isEmpty();
        assertThat(verifier.verify("Bearer ucpat_not-a-jwt")).isEmpty();
    }

    @Test
    void disabledWithoutSecret() {
        HmacBuyerTokenVerifier off = new HmacBuyerTokenVerifier(new UcpBuyerTokenProperties("", "aionn-identity"),
                Clock.systemUTC());
        assertThat(off.isEnabled()).isFalse();
        assertThat(off.verify("Bearer " + sign(SECRET, claims("aionn-identity", NOW.getEpochSecond() + 600))))
                .isEmpty();
    }

    private static String claims(String iss, long exp) {
        return "{\"sub\":\"user-1\",\"roles\":[\"BUYER\"],\"iss\":\"" + iss + "\",\"exp\":" + exp + "}";
    }

    private static String sign(String secret, String claimsJson) {
        try {
            Base64.Encoder enc = Base64.getUrlEncoder().withoutPadding();
            String head = enc.encodeToString("{\"alg\":\"HS256\"}".getBytes(StandardCharsets.UTF_8));
            String body = enc.encodeToString(claimsJson.getBytes(StandardCharsets.UTF_8));
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return head + "." + body + "." + enc.encodeToString(
                    mac.doFinal((head + "." + body).getBytes(StandardCharsets.US_ASCII)));
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }
}
