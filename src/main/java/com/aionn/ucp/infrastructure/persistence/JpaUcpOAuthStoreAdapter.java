package com.aionn.ucp.infrastructure.persistence;

import com.aionn.ucp.application.port.out.UcpOAuthStorePort;
import com.aionn.ucp.infrastructure.persistence.entity.UcpOAuthCodeEntity;
import com.aionn.ucp.infrastructure.persistence.entity.UcpOAuthTokenEntity;
import com.aionn.ucp.infrastructure.persistence.repository.UcpOAuthCodeRepository;
import com.aionn.ucp.infrastructure.persistence.repository.UcpOAuthTokenRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

@Component
@RequiredArgsConstructor
public class JpaUcpOAuthStoreAdapter implements UcpOAuthStorePort {

    private final UcpOAuthCodeRepository codeRepository;
    private final UcpOAuthTokenRepository tokenRepository;

    @Override
    @Transactional
    public void saveCode(AuthorizationCode code) {
        codeRepository.save(UcpOAuthCodeEntity.builder()
                .codeHash(code.codeHash())
                .clientId(code.clientId())
                .customerId(code.customerId())
                .redirectUri(code.redirectUri())
                .scopes(List.copyOf(code.scopes()))
                .codeChallenge(code.codeChallenge())
                .createdAt(Instant.now())
                .expiresAt(code.expiresAt())
                .build());
    }

    @Override
    @Transactional
    public Optional<AuthorizationCode> consumeCode(String codeHash, Instant now) {
        if (codeRepository.consume(codeHash, now) != 1) {
            return Optional.empty();
        }
        return codeRepository.findById(codeHash).map(e -> new AuthorizationCode(
                e.getCodeHash(), e.getClientId(), e.getCustomerId(), e.getRedirectUri(),
                e.getScopes() != null ? List.copyOf(e.getScopes()) : List.of(),
                e.getCodeChallenge(), e.getExpiresAt()));
    }

    @Override
    @Transactional
    public void saveToken(TokenRecord token) {
        tokenRepository.save(UcpOAuthTokenEntity.builder()
                .tokenHash(token.tokenHash())
                .tokenType(token.tokenType())
                .clientId(token.clientId())
                .customerId(token.customerId())
                .linkId(token.linkId())
                .scopes(List.copyOf(token.scopes()))
                .refreshHash(token.refreshHash())
                .issuedAt(token.issuedAt())
                .expiresAt(token.expiresAt())
                .revokedAt(token.revokedAt())
                .build());
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<TokenRecord> findToken(String tokenHash) {
        return tokenRepository.findById(tokenHash).map(e -> new TokenRecord(
                e.getTokenHash(), e.getTokenType(), e.getClientId(), e.getCustomerId(), e.getLinkId(),
                e.getScopes() != null ? List.copyOf(e.getScopes()) : List.of(),
                e.getRefreshHash(), e.getIssuedAt(), e.getExpiresAt(), e.getRevokedAt()));
    }

    @Override
    @Transactional
    public void revokeToken(String tokenHash, Instant now) {
        tokenRepository.revokeTokenAndChildren(tokenHash, now);
    }

    @Override
    @Transactional
    public void revokeByLink(String linkId, Instant now) {
        tokenRepository.revokeByLink(linkId, now);
    }
}
