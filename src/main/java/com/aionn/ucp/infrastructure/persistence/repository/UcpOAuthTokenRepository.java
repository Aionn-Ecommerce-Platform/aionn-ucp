package com.aionn.ucp.infrastructure.persistence.repository;

import com.aionn.ucp.infrastructure.persistence.entity.UcpOAuthTokenEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;

public interface UcpOAuthTokenRepository extends JpaRepository<UcpOAuthTokenEntity, String> {

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE UcpOAuthTokenEntity t
               SET t.revokedAt = :now
             WHERE (t.tokenHash = :tokenHash OR t.refreshHash = :tokenHash)
               AND t.revokedAt IS NULL
            """)
    int revokeTokenAndChildren(@Param("tokenHash") String tokenHash, @Param("now") Instant now);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE UcpOAuthTokenEntity t
               SET t.revokedAt = :now
             WHERE t.linkId = :linkId
               AND t.revokedAt IS NULL
            """)
    int revokeByLink(@Param("linkId") String linkId, @Param("now") Instant now);
}
