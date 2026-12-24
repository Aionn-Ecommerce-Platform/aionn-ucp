package com.aionn.ucp.application.port.out;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Persistence for authorization codes and tokens. Implementations store only hashes of
 * the raw values; callers pass and look up by hash.
 */
public interface UcpOAuthStorePort {

    String TYPE_ACCESS = "ACCESS";
    String TYPE_REFRESH = "REFRESH";

    record AuthorizationCode(
            String codeHash,
            String clientId,
            String customerId,
            String redirectUri,
            List<String> scopes,
            String codeChallenge,
            Instant expiresAt) {
    }

    record TokenRecord(
            String tokenHash,
            String tokenType,
            String clientId,
            String customerId,
            String linkId,
            List<String> scopes,
            String refreshHash,
            Instant issuedAt,
            Instant expiresAt,
            Instant revokedAt) {

        public boolean isActive(Instant now) {
            return revokedAt == null && expiresAt != null && expiresAt.isAfter(now);
        }
    }

    void saveCode(AuthorizationCode code);

    /**
     * Atomically marks the code as consumed and returns it. Returns empty when the code does
     * not exist or was already consumed, so a code can be redeemed at most once.
     */
    Optional<AuthorizationCode> consumeCode(String codeHash, Instant now);

    void saveToken(TokenRecord token);

    Optional<TokenRecord> findToken(String tokenHash);

    /** Revokes one token; for a refresh token also revokes the access tokens issued from it. */
    void revokeToken(String tokenHash, Instant now);

    /** Revokes every token issued under an identity link. */
    void revokeByLink(String linkId, Instant now);
}
