package com.aionn.ucp.adapter.rest.contract;

import com.aionn.ucp.adapter.rest.advice.UcpControllerAdvice;
import com.aionn.ucp.adapter.rest.controller.UcpCartController;
import com.aionn.ucp.adapter.rest.support.UcpCallerResolver;
import com.aionn.ucp.application.cart.UcpCartApplicationService;
import com.aionn.ucp.application.port.out.UcpIdentityLinkPort;
import com.aionn.ucp.domain.exception.UcpProtocolException;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Clock;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Contract test for UCP error responses: both protocol exceptions and framework validation
 * errors must serialize to the pinned common/types/error_response.json schema.
 */
@ExtendWith(MockitoExtension.class)
class UcpErrorResponseContractTest extends AbstractUcpRestContractTest {

    @Mock
    private UcpCartApplicationService cartService;
    @Mock
    private UcpIdentityLinkPort identityLinkPort;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders
                .standaloneSetup(new UcpCartController(cartService,
                        new UcpCallerResolver(identityLinkPort, Clock.systemUTC())))
                .setControllerAdvice(new UcpControllerAdvice())
                .build();
    }

    @Test
    void protocolErrorResponseMatchesPinnedUcpErrorSchema() throws Exception {
        when(cartService.getCart("missing", "user-1")).thenThrow(
                new UcpProtocolException(404, "not_found", "Cart not found", "error", "$.id"));

        UsernamePasswordAuthenticationToken auth = new UsernamePasswordAuthenticationToken(
                "user-1", null, List.of(new SimpleGrantedAuthority("ROLE_BUYER")));
        MvcResult result = mockMvc.perform(get("/ucp/v1/carts/missing").principal(auth))
                .andExpect(status().isNotFound())
                .andReturn();

        JsonNode body = json(result);
        assertThat(body.at("/ucp/status").asText()).isEqualTo("error");
        assertThat(body.at("/messages/0/code").asText()).isEqualTo("not_found");
        assertThatCode(() -> schemaValidator.validateErrorResponse(body)).doesNotThrowAnyException();
    }

    @Test
    void malformedJsonErrorResponseMatchesPinnedUcpErrorSchema() throws Exception {
        MvcResult result = mockMvc.perform(post("/ucp/v1/carts")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{not-json"))
                .andExpect(status().isBadRequest())
                .andReturn();

        JsonNode body = json(result);
        assertThat(body.at("/ucp/status").asText()).isEqualTo("error");
        assertThatCode(() -> schemaValidator.validateErrorResponse(body)).doesNotThrowAnyException();
    }
}
