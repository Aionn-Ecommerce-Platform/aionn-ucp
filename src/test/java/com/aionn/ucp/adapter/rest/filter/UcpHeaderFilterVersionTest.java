package com.aionn.ucp.adapter.rest.filter;

import com.aionn.ucp.application.port.out.UcpPlatformProfilePort;
import com.aionn.ucp.infrastructure.config.UcpProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Request-time version negotiation through the platform profile named in {@code UCP-Agent}. */
class UcpHeaderFilterVersionTest {

    private static final String PROFILE = "https://platform.example/profile.json";

    private final UcpPlatformProfilePort profiles = mock(UcpPlatformProfilePort.class);
    private final UcpHeaderFilter filter = new UcpHeaderFilter(new UcpProperties("2026-08-25",
            "http://localhost:8080/ucp/v1", "Test", Set.of("https://ucp.dev/schemas/"), false,
            new UcpProperties.Capabilities(true, true, true, true, true), "", "VND", ""),
            Optional.empty(), Optional.of(profiles));

    private MockHttpServletResponse post(String path, String agent) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", path);
        request.setContentType("application/json");
        if (agent != null) {
            request.addHeader(UcpHeaderFilter.HEADER_UCP_AGENT, agent);
        }
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(request, response, chain);
        if (chain.getRequest() != null) {
            response.setStatus(201);
        }
        return response;
    }

    private void declares(String version) {
        when(profiles.fetch(PROFILE)).thenReturn(Optional.of(
                new UcpPlatformProfilePort.PlatformProfile(PROFILE, version, null)));
    }

    @Test
    void refusesANewerPlatformVersionBeforeAnythingIsCreated() throws Exception {
        declares("2099-01-01");

        MockHttpServletResponse response = post("/ucp/v1/checkout-sessions", "profile=\"" + PROFILE + "\"");

        assertThat(response.getStatus()).isEqualTo(422);
        JsonNode body = new ObjectMapper().readTree(response.getContentAsString());
        assertThat(body.at("/ucp/status").asText()).isEqualTo("error");
        assertThat(body.at("/messages/0/code").asText()).isEqualTo("version_unsupported");
        assertThat(body.has("id")).isFalse();
    }

    @Test
    void servesTheSameOrAnOlderPlatformVersion() throws Exception {
        declares("2026-08-25");
        assertThat(post("/ucp/v1/checkout-sessions", "profile=\"" + PROFILE + "\"").getStatus()).isEqualTo(201);

        declares("2026-04-08");
        assertThat(post("/ucp/v1/carts", "profile=\"" + PROFILE + "\"").getStatus()).isEqualTo(201);
    }

    @Test
    void anUnreadableProfileOrOneWithoutVersionDoesNotBlockTheRequest() throws Exception {
        when(profiles.fetch(PROFILE)).thenReturn(Optional.empty());
        assertThat(post("/ucp/v1/checkout-sessions", "profile=\"" + PROFILE + "\"").getStatus()).isEqualTo(201);

        declares(null);
        assertThat(post("/ucp/v1/checkout-sessions", "profile=\"" + PROFILE + "\"").getStatus()).isEqualTo(201);
    }

    @Test
    void onlyRestShoppingRequestsWithAProfileAreChecked() throws Exception {
        post("/ucp/v1/checkout-sessions", "Gemini/1.0");
        post("/ucp/mcp", "profile=\"" + PROFILE + "\"");
        post("/ucp/v1/checkout-sessions", null);

        verify(profiles, never()).fetch(anyString());
    }
}
