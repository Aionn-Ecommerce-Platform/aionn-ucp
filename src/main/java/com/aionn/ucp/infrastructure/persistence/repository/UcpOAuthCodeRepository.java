package com.aionn.ucp.infrastructure.persistence.repository;

import com.aionn.ucp.infrastructure.persistence.entity.UcpOAuthCodeEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;

public interface UcpOAuthCodeRepository extends JpaRepository<UcpOAuthCodeEntity, String> {

    /** Marks an unconsumed code as consumed; returns 1 only for the first caller. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE UcpOAuthCodeEntity c
               SET c.consumedAt = :now
             WHERE c.codeHash = :codeHash
               AND c.consumedAt IS NULL
            """)
    int consume(@Param("codeHash") String codeHash, @Param("now") Instant now);
}
