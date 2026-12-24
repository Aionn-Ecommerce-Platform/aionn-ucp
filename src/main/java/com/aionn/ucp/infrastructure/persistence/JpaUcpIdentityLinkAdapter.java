package com.aionn.ucp.infrastructure.persistence;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.PlatformTransactionManager;

import com.aionn.ucp.adapter.rest.dto.identity.UcpIdentityModels.UcpIdentityLinkRequest;
import com.aionn.ucp.adapter.rest.dto.identity.UcpIdentityModels.UcpIdentityLinkResponse;
import com.aionn.ucp.application.port.out.UcpIdentityLinkPort;
import com.aionn.ucp.infrastructure.persistence.entity.UcpIdentityLinkEntity;
import com.aionn.ucp.infrastructure.persistence.repository.UcpIdentityLinkRepository;
import com.aionn.ucp.infrastructure.persistence.repository.UcpOAuthTokenRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;


@Component
@Primary
public class JpaUcpIdentityLinkAdapter implements UcpIdentityLinkPort {

    private final UcpIdentityLinkRepository repository;
    private final UcpOAuthTokenRepository oauthTokenRepository;
    private final Clock clock;
    private final TransactionTemplate transactionTemplate;

    public JpaUcpIdentityLinkAdapter(UcpIdentityLinkRepository repository, Clock clock,
            PlatformTransactionManager txManager) {
        this(repository, null, clock, txManager);
    }

    @Autowired
    public JpaUcpIdentityLinkAdapter(UcpIdentityLinkRepository repository,
            UcpOAuthTokenRepository oauthTokenRepository, Clock clock, PlatformTransactionManager txManager) {
        this.repository = repository;
        this.oauthTokenRepository = oauthTokenRepository;
        this.clock = clock != null ? clock : Clock.systemUTC();
        this.transactionTemplate = new TransactionTemplate(txManager);
        this.transactionTemplate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }






    @Override
    public UcpIdentityLinkResponse saveLink(UcpIdentityLinkRequest request) {
        try {
            return transactionTemplate.execute(status -> doUpsert(request));
        } catch (DataIntegrityViolationException conflict) {
            return transactionTemplate.execute(status -> doUpsert(request));
        }
    }

    private UcpIdentityLinkResponse doUpsert(UcpIdentityLinkRequest request) {
        Instant now = clock.instant();
        UcpIdentityLinkEntity entity = repository
                .findByPlatformIdAndPlatformSubject(request.platformId(), request.platformSubject())
                .map(existing -> {
                    // Re-saving an OAuth link (for example through the direct REST linking
                    // endpoint) is a new grant: retire every token issued under the old one.
                    if (oauthTokenRepository != null && isOAuthLink(existing)) {
                        oauthTokenRepository.revokeByLink(existing.getLinkId(), now);
                    }
                    // Re-save keeps the stable linkId and linkedAt; status/metadata/scopes refresh.
                    existing.setCustomerId(request.customerId());
                    existing.setStatus("ACTIVE");
                    existing.setScopes(request.scopes() != null ? request.scopes() : Collections.emptyList());
                    existing.setMetadata(request.metadata() != null ? request.metadata() : Collections.emptyMap());
                    existing.setExpiresAt(null);
                    return existing;
                })
                .orElseGet(() -> UcpIdentityLinkEntity.builder()
                        .linkId("idlink_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16))
                        .platformId(request.platformId())
                        .platformSubject(request.platformSubject())
                        .customerId(request.customerId())
                        .status("ACTIVE")
                        .scopes(request.scopes() != null ? request.scopes() : Collections.emptyList())
                        .linkedAt(clock.instant())
                        .expiresAt(null)
                        .metadata(request.metadata() != null ? request.metadata() : Collections.emptyMap())
                        .build());
        return toResponse(repository.saveAndFlush(entity));
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<UcpIdentityLinkResponse> findByPlatformAndSubject(String platformId, String platformSubject) {
        if (platformId == null || platformSubject == null) {
            return Optional.empty();
        }
        return repository.findByPlatformIdAndPlatformSubject(platformId, platformSubject)
                .map(this::toResponse);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<UcpIdentityLinkResponse> findByCustomerId(String customerId) {
        if (customerId == null) {
            return Optional.empty();
        }
        return repository.findFirstByCustomerId(customerId).map(this::toResponse);
    }

    @Override
    @Transactional(readOnly = true)
    public List<UcpIdentityLinkResponse> findAllByCustomerId(String customerId) {
        if (customerId == null) {
            return List.of();
        }
        return repository.findAllByCustomerIdOrderByLinkedAtDesc(customerId).stream()
                .map(this::toResponse)
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<UcpIdentityLinkResponse> findByLinkId(String linkId) {
        if (linkId == null) {
            return Optional.empty();
        }
        return repository.findById(linkId).map(this::toResponse);
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean revokeLink(String platformId, String platformSubject) {
        if (platformId == null || platformSubject == null) {
            return false;
        }
        Instant now = clock.instant();
        boolean revoked = repository.revokeByPlatformAndSubject(platformId, platformSubject, now) > 0;
        if (oauthTokenRepository != null) {
            // Every OAuth token issued under the link dies with it.
            repository.findByPlatformIdAndPlatformSubject(platformId, platformSubject)
                    .ifPresent(link -> oauthTokenRepository.revokeByLink(link.getLinkId(), now));
        }
        return revoked;
    }

    private static boolean isOAuthLink(UcpIdentityLinkEntity entity) {
        return entity.getMetadata() != null && "oauth".equals(entity.getMetadata().get("link_type"));
    }

    private UcpIdentityLinkResponse toResponse(UcpIdentityLinkEntity e) {
        return new UcpIdentityLinkResponse(
                e.getLinkId(),
                e.getPlatformId(),
                e.getPlatformSubject(),
                e.getCustomerId(),
                e.getStatus(),
                e.getScopes() != null ? e.getScopes() : Collections.emptyList(),
                e.getLinkedAt(),
                e.getExpiresAt(),
                e.getMetadata() != null ? e.getMetadata() : Collections.emptyMap());
    }
}
