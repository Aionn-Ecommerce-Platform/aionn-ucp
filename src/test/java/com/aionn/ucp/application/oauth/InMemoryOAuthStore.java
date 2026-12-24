package com.aionn.ucp.application.oauth;

import com.aionn.ucp.application.port.out.UcpOAuthStorePort;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/** In-memory {@link UcpOAuthStorePort} with the same semantics as the JPA adapter. */
final class InMemoryOAuthStore implements UcpOAuthStorePort {

    private final Map<String, AuthorizationCode> codes = new HashMap<>();
    private final Map<String, Instant> consumed = new HashMap<>();
    private final Map<String, TokenRecord> tokens = new HashMap<>();

    @Override
    public void saveCode(AuthorizationCode code) {
        codes.put(code.codeHash(), code);
    }

    @Override
    public Optional<AuthorizationCode> consumeCode(String codeHash, Instant now) {
        if (!codes.containsKey(codeHash) || consumed.containsKey(codeHash)) {
            return Optional.empty();
        }
        consumed.put(codeHash, now);
        return Optional.of(codes.get(codeHash));
    }

    @Override
    public void saveToken(TokenRecord token) {
        tokens.put(token.tokenHash(), token);
    }

    @Override
    public Optional<TokenRecord> findToken(String tokenHash) {
        return Optional.ofNullable(tokens.get(tokenHash));
    }

    @Override
    public void revokeToken(String tokenHash, Instant now) {
        tokens.replaceAll((k, t) -> (k.equals(tokenHash) || tokenHash.equals(t.refreshHash()))
                && t.revokedAt() == null ? revoked(t, now) : t);
    }

    @Override
    public void revokeByLink(String linkId, Instant now) {
        tokens.replaceAll((k, t) -> linkId.equals(t.linkId()) && t.revokedAt() == null ? revoked(t, now) : t);
    }

    private static TokenRecord revoked(TokenRecord t, Instant now) {
        return new TokenRecord(t.tokenHash(), t.tokenType(), t.clientId(), t.customerId(), t.linkId(),
                t.scopes(), t.refreshHash(), t.issuedAt(), t.expiresAt(), now);
    }
}
