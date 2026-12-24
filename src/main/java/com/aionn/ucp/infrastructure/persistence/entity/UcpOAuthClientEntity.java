package com.aionn.ucp.infrastructure.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.List;

/** An OAuth client registered at runtime through Dynamic Client Registration (RFC 7591). */
@Entity
@Table(name = "ucp_oauth_clients")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class UcpOAuthClientEntity {

    @Id
    @Column(name = "client_id", nullable = false, length = 120)
    private String clientId;

    @Column(name = "client_name", nullable = false, length = 200)
    private String clientName;

    @Column(name = "platform_id", nullable = false, length = 120)
    private String platformId;

    @Column(name = "client_secret_sha256", length = 64)
    private String clientSecretSha256;

    @Column(name = "token_endpoint_auth_method", nullable = false, length = 40)
    private String tokenEndpointAuthMethod;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "redirect_uris", columnDefinition = "jsonb", nullable = false)
    private List<String> redirectUris;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "allowed_scopes", columnDefinition = "jsonb")
    private List<String> allowedScopes;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;
}
