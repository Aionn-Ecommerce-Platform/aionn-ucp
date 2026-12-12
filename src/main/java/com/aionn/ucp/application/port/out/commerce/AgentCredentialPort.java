package com.aionn.ucp.application.port.out.commerce;

import java.util.Optional;
import java.util.Set;

/**
 * Authenticates an external agent credential and exposes the scopes granted to it.
 * Adapters (for example UCP) use this port instead of talking to the identity
 * persistence model directly.
 */
public interface AgentCredentialPort {

    Optional<AgentCredential> authenticate(String apiKey);

    record AgentCredential(String agentId, String ownerId, Set<String> permissions) {

        public AgentCredential {
            permissions = permissions == null ? Set.of() : Set.copyOf(permissions);
        }
    }
}
