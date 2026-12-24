package com.aionn.ucp.application.port.out;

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

    Optional<OAuthClient> findClient(String clientId);

    Optional<OAuthClient> findByPlatformId(String platformId);
}
