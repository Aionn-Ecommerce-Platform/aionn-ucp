package com.aionn.ucp.infrastructure.oauth;

import com.aionn.ucp.application.port.out.UcpOAuthClientPort.NewOAuthClient;
import com.aionn.ucp.application.port.out.UcpOAuthClientPort.OAuthClient;
import com.aionn.ucp.infrastructure.config.UcpOAuthProperties;
import com.aionn.ucp.infrastructure.persistence.entity.UcpOAuthClientEntity;
import com.aionn.ucp.infrastructure.persistence.repository.UcpOAuthClientRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class UcpOAuthClientRegistryAdapterTest {

    private static final Instant NOW = Instant.parse("2026-12-24T08:00:00Z");

    @Mock
    private UcpOAuthClientRepository repository;

    private UcpOAuthClientRegistryAdapter adapter;

    @BeforeEach
    void setUp() {
        UcpOAuthProperties properties = new UcpOAuthProperties("", "", Duration.ofHours(1),
                Duration.ofDays(30), Duration.ofMinutes(5),
                """
                [{"client_id":"demo","client_name":"Demo","platform_id":"partner",
                  "client_secret_sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                  "redirect_uris":["http://127.0.0.1/callback"],
                  "scopes":["dev.ucp.shopping.order:read"]}]
                """);
        adapter = new UcpOAuthClientRegistryAdapter(properties, repository);
    }

    @Test
    void findsConfiguredClientsWithoutHittingTheDatabase() {
        OAuthClient client = adapter.findClient("demo").orElseThrow();

        assertThat(client.clientName()).isEqualTo("Demo");
        assertThat(client.platformId()).isEqualTo("partner");
        assertThat(client.isPublic()).isFalse();
        assertThat(adapter.findByPlatformId("partner")).contains(client);
        assertThat(adapter.findClient("missing")).isEmpty();
        assertThat(adapter.findClient(null)).isEmpty();
    }

    @Test
    void fallsBackToDynamicallyRegisteredClients() {
        UcpOAuthClientEntity entity = UcpOAuthClientEntity.builder()
                .clientId("ucpdcr_abc")
                .clientName("Gemini")
                .platformId("ucpdcr_abc")
                .tokenEndpointAuthMethod("none")
                .redirectUris(List.of("https://gemini.google.com/callback"))
                .allowedScopes(List.of("dev.ucp.shopping.order:read"))
                .createdAt(NOW)
                .build();
        when(repository.findById("ucpdcr_abc")).thenReturn(Optional.of(entity));
        when(repository.findFirstByPlatformId("ucpdcr_abc")).thenReturn(Optional.of(entity));

        OAuthClient client = adapter.findClient("ucpdcr_abc").orElseThrow();

        assertThat(client.clientName()).isEqualTo("Gemini");
        assertThat(client.isPublic()).isTrue();
        assertThat(client.redirectUris()).containsExactly("https://gemini.google.com/callback");
        assertThat(client.allowedScopes()).containsExactly("dev.ucp.shopping.order:read");
        assertThat(adapter.findByPlatformId("ucpdcr_abc")).contains(client);
        assertThat(adapter.findClient("missing")).isEmpty();
        assertThat(adapter.findByPlatformId(null)).isEmpty();
    }

    @Test
    void registersAnewClient() {
        when(repository.saveAndFlush(any(UcpOAuthClientEntity.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        OAuthClient stored = adapter.registerClient(new NewOAuthClient("ucpdcr_new", "Claude", "ucpdcr_new",
                "hash", "none", List.of("https://claude.ai/callback"), List.of(), NOW));

        ArgumentCaptor<UcpOAuthClientEntity> captor = ArgumentCaptor.forClass(UcpOAuthClientEntity.class);
        verify(repository).saveAndFlush(captor.capture());
        UcpOAuthClientEntity saved = captor.getValue();
        assertThat(saved.getClientId()).isEqualTo("ucpdcr_new");
        assertThat(saved.getClientName()).isEqualTo("Claude");
        assertThat(saved.getPlatformId()).isEqualTo("ucpdcr_new");
        assertThat(saved.getClientSecretSha256()).isEqualTo("hash");
        assertThat(saved.getTokenEndpointAuthMethod()).isEqualTo("none");
        assertThat(saved.getRedirectUris()).containsExactly("https://claude.ai/callback");
        assertThat(saved.getAllowedScopes()).isEmpty();
        assertThat(saved.getCreatedAt()).isEqualTo(NOW);
        assertThat(stored.clientId()).isEqualTo("ucpdcr_new");
        assertThat(stored.redirectUris()).containsExactly("https://claude.ai/callback");
    }

    @Test
    void rejectsMalformedClientConfiguration() {
        for (String bad : List.of(
                "{\"not\":\"an array\"}",
                // Malformed secret hash must not downgrade the client to public.
                "[{\"client_id\":\"c\",\"platform_id\":\"p\",\"redirect_uris\":[\"https://x/cb\"],"
                        + "\"client_secret_sha256\":\"not-a-hash\"}]",
                "[{\"client_id\":\"c\",\"platform_id\":\"p\",\"redirect_uris\":[\"https://x/cb\"],"
                        + "\"client_secret_sha256\":\"\"}]",
                "[{\"client_id\":\"c\",\"platform_id\":\"p\",\"redirect_uris\":[\"https://x/cb\"],"
                        + "\"scopes\":\"dev.ucp.shopping.order:read\"}]",
                "[{\"client_id\":\"c\",\"platform_id\":\"p\",\"redirect_uris\":[\"https://x/cb\"],"
                        + "\"scopes\":[\"dev.ucp.shopping.unknown:read\"]}]")) {
            UcpOAuthProperties malformed = new UcpOAuthProperties("", "", Duration.ofHours(1),
                    Duration.ofDays(30), Duration.ofMinutes(5), bad);
            org.assertj.core.api.Assertions.assertThatThrownBy(
                            () -> new UcpOAuthClientRegistryAdapter(malformed, repository))
                    .as("config %s", bad)
                    .isInstanceOf(IllegalStateException.class);
        }
    }
}
