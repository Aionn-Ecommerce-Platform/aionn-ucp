package com.aionn.ucp.infrastructure.persistence.repository;

import com.aionn.ucp.infrastructure.persistence.entity.UcpOAuthClientEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface UcpOAuthClientRepository extends JpaRepository<UcpOAuthClientEntity, String> {

    Optional<UcpOAuthClientEntity> findFirstByPlatformId(String platformId);
}
