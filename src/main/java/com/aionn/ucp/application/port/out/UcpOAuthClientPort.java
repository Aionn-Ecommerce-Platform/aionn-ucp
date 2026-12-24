package com.aionn.ucp.application.port.out;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** Registry of OAuth clients (partner platforms) allowed to run the identity-linking flow. */
public interface UcpOAuthClientPort {

    /** Client authentication methods supported at the token and revocation endpoints. */
    String AUTH_CLIENT_SECRET_BASIC = "client_secret_basic";
    String AUTH_CLIENT_SECRET_POST = "client_secret_post";
    String AUTH_NONE = "none";

    record OAuthClient(
            String clientId,
            String clientName,
            String platformId,
            // Hex SHA-256 of the client secret; null for public clients (auth method "none").
            String clientSecretSha256,
            List<String> redirectUris,
            List<String> allowedScopes) {

        public boolean isPublic() {
            return clientSecretSha256 == null || clientSecretSha256.isBlank();
        }
    }

    /** A client created at runtime through Dynamic Client Registration (RFC 7591). */
    record NewOAuthClient(
            String clientId,
            String clientName,
            String platformId,
            // Hex SHA-256 of the client secret; null for public clients.
            String clientSecretSha256,
            String tokenEndpointAuthMethod,
            List<String> redirectUris,
            List<String> allowedScopes,
            Instant createdAt) {
    }

    Optional<OAuthClient> findClient(String clientId);

    Optional<OAuthClient> findByPlatformId(String platformId);

    /** Persists a dynamically registered client and returns its stored form. */
    OAuthClient registerClient(NewOAuthClient client);

    /** Number of dynamically registered clients currently stored (for admission control). */
    long countDynamicClients();
}
