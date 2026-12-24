package com.aionn.ucp.infrastructure.oauth;

import com.aionn.ucp.application.port.out.UcpOAuthClientPort;
import com.aionn.ucp.infrastructure.config.UcpOAuthProperties;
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
 * OAuth clients registered through configuration ({@code aionn.ucp.oauth.clients}, a JSON array).
 * Each client is bound to a platform id, so identity links created through OAuth share the same
 * platform namespace as links created with that platform's API key.
 */
@Slf4j
@Component
public class ConfiguredUcpOAuthClientAdapter implements UcpOAuthClientPort {

    private final Map<String, OAuthClient> clients;

    public ConfiguredUcpOAuthClientAdapter(UcpOAuthProperties properties) {
        this.clients = parse(properties != null ? properties.clients() : null);
        log.info("Registered {} UCP OAuth client(s): {}", clients.size(), clients.keySet());
    }

    @Override
    public Optional<OAuthClient> findClient(String clientId) {
        return clientId == null ? Optional.empty() : Optional.ofNullable(clients.get(clientId));
    }

    @Override
    public Optional<OAuthClient> findByPlatformId(String platformId) {
        if (platformId == null) {
            return Optional.empty();
        }
        return clients.values().stream().filter(c -> platformId.equals(c.platformId())).findFirst();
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
            List<String> redirects = strings(node.get("redirect_uris"));
            if (clientId == null || platformId == null || redirects.isEmpty()) {
                throw new IllegalStateException(
                        "Each OAuth client needs client_id, platform_id and at least one redirect_uri");
            }
            String name = text(node, "client_name");
            out.put(clientId, new OAuthClient(clientId, name != null ? name : clientId, platformId,
                    text(node, "client_secret_sha256"), redirects, strings(node.get("scopes"))));
        }
        return out;
    }

    private static String text(JsonNode node, String field) {
        JsonNode v = node.get(field);
        return v != null && v.isTextual() && !v.asText().isBlank() ? v.asText().trim() : null;
    }

    private static List<String> strings(JsonNode node) {
        List<String> out = new ArrayList<>();
        if (node != null && node.isArray()) {
            node.forEach(v -> {
                if (v.isTextual() && !v.asText().isBlank()) {
                    out.add(v.asText().trim());
                }
            });
        }
        return List.copyOf(out);
    }
}
