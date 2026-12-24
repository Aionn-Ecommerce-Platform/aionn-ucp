package com.aionn.ucp.infrastructure.oauth;

import com.aionn.ucp.application.oauth.UcpOAuthScopes;
import com.aionn.ucp.application.port.out.UcpOAuthClientPort;
import com.aionn.ucp.infrastructure.config.UcpOAuthProperties;
import com.aionn.ucp.infrastructure.persistence.entity.UcpOAuthClientEntity;
import com.aionn.ucp.infrastructure.persistence.repository.UcpOAuthClientRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * OAuth client registry combining two sources: statically configured clients
 * ({@code aionn.ucp.oauth.clients}, a JSON array) and clients self-registered at runtime
 * through Dynamic Client Registration ({@code ucp_oauth_clients}). Each client is bound to a
 * platform id, so identity links created through OAuth share the same platform namespace as
 * links created with that platform's API key; a dynamic client is its own platform.
 */
@Slf4j
@Component
public class UcpOAuthClientRegistryAdapter implements UcpOAuthClientPort {

    private final Map<String, OAuthClient> configured;
    private final UcpOAuthClientRepository repository;

    public UcpOAuthClientRegistryAdapter(UcpOAuthProperties properties, UcpOAuthClientRepository repository) {
        this.configured = parse(properties != null ? properties.clients() : null);
        this.repository = repository;
        log.info("Registered {} configured UCP OAuth client(s): {}", configured.size(), configured.keySet());
    }

    @Override
    public Optional<OAuthClient> findClient(String clientId) {
        if (clientId == null) {
            return Optional.empty();
        }
        OAuthClient fromConfig = configured.get(clientId);
        if (fromConfig != null) {
            return Optional.of(fromConfig);
        }
        return repository.findById(clientId).map(UcpOAuthClientRegistryAdapter::toModel);
    }

    @Override
    public Optional<OAuthClient> findByPlatformId(String platformId) {
        if (platformId == null) {
            return Optional.empty();
        }
        return configured.values().stream()
                .filter(c -> platformId.equals(c.platformId()))
                .findFirst()
                .or(() -> repository.findFirstByPlatformId(platformId).map(UcpOAuthClientRegistryAdapter::toModel));
    }

    @Override
    public OAuthClient registerClient(NewOAuthClient client) {
        UcpOAuthClientEntity entity = UcpOAuthClientEntity.builder()
                .clientId(client.clientId())
                .clientName(client.clientName())
                .platformId(client.platformId())
                .clientSecretSha256(client.clientSecretSha256())
                .tokenEndpointAuthMethod(client.tokenEndpointAuthMethod())
                .redirectUris(List.copyOf(client.redirectUris()))
                .allowedScopes(List.copyOf(client.allowedScopes()))
                .createdAt(client.createdAt())
                .build();
        UcpOAuthClientEntity saved = repository.saveAndFlush(entity);
        log.info("Registered dynamic UCP OAuth client '{}' ({}), platform '{}', auth method {}",
                saved.getClientId(), saved.getClientName(), saved.getPlatformId(),
                saved.getTokenEndpointAuthMethod());
        return toModel(saved);
    }

    @Override
    public long countDynamicClients() {
        return repository.count();
    }

    private static OAuthClient toModel(UcpOAuthClientEntity entity) {
        return new OAuthClient(
                entity.getClientId(),
                entity.getClientName(),
                entity.getPlatformId(),
                entity.getClientSecretSha256(),
                entity.getRedirectUris() != null ? List.copyOf(entity.getRedirectUris()) : List.of(),
                entity.getAllowedScopes() != null ? List.copyOf(entity.getAllowedScopes()) : List.of());
    }

    static Map<String, OAuthClient> parse(String json) {
        Map<String, OAuthClient> out = new LinkedHashMap<>();
        if (json == null || json.isBlank()) {
            return out;
        }
        JsonNode root;
        try {
            root = new ObjectMapper().readTree(json);
        } catch (Exception ex) {
            throw new IllegalStateException("aionn.ucp.oauth.clients is not valid JSON: " + ex.getMessage(), ex);
        }
        if (!root.isArray()) {
            throw new IllegalStateException("aionn.ucp.oauth.clients must be a JSON array");
        }
        for (JsonNode node : root) {
            String clientId = text(node, "client_id");
            String platformId = text(node, "platform_id");
            List<String> redirects = stringArray(node.get("redirect_uris"), "redirect_uris");
            if (clientId == null || platformId == null || redirects.isEmpty()) {
                throw new IllegalStateException(
                        "Each OAuth client needs client_id, platform_id and at least one redirect_uri");
            }
            String name = text(node, "client_name");
            out.put(clientId, new OAuthClient(clientId, name != null ? name : clientId, platformId,
                    secretHash(node), redirects, scopes(node.get("scopes"))));
        }
        return out;
    }

    private static String text(JsonNode node, String field) {
        JsonNode v = node.get(field);
        return v != null && v.isTextual() && !v.asText().isBlank() ? v.asText().trim() : null;
    }

    /**
     * An omitted or null {@code client_secret_sha256} means a public client; any value that is
     * present must be a 64-character hex SHA-256 hash. A malformed value must never silently
     * downgrade a confidential client to a public one.
     */
    private static String secretHash(JsonNode node) {
        JsonNode value = node.get("client_secret_sha256");
        if (value == null || value.isNull()) {
            return null;
        }
        String hash = value.isTextual() ? value.asText().trim() : "";
        if (!hash.matches("(?i)[0-9a-f]{64}")) {
            throw new IllegalStateException(
                    "client_secret_sha256 must be a 64-character hex SHA-256 hash when present");
        }
        return hash.toLowerCase(java.util.Locale.ROOT);
    }

    private static List<String> stringArray(JsonNode node, String field) {
        List<String> out = new ArrayList<>();
        if (node == null || node.isNull()) {
            return List.of();
        }
        if (!node.isArray()) {
            throw new IllegalStateException(field + " must be an array of strings");
        }
        for (JsonNode value : node) {
            if (!value.isTextual() || value.asText().isBlank()) {
                throw new IllegalStateException(field + " must contain only non-empty strings");
            }
            out.add(value.asText().trim());
        }
        return List.copyOf(out);
    }

    private static List<String> scopes(JsonNode node) {
        List<String> scopes = stringArray(node, "scopes");
        for (String scope : scopes) {
            if (!UcpOAuthScopes.isSupported(scope)) {
                throw new IllegalStateException("Unsupported OAuth scope in client configuration: " + scope);
            }
        }
        return scopes;
    }
}
