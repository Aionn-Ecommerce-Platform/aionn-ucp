package com.aionn.ucp.infrastructure.web.idempotency;

import com.aionn.ucp.infrastructure.web.RequestAttributeKeys;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.method.HandlerMethod;

import java.time.Duration;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class IdempotencyInterceptorTest {

    @Mock
    private RedisIdempotencyStore redisIdempotencyStore;

    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();
    private IdempotencyProperties properties;
    private IdempotencyInterceptor interceptor;

    @BeforeEach
    void setUp() {
        properties = new IdempotencyProperties();
        interceptor = new IdempotencyInterceptor(objectMapper, redisIdempotencyStore, properties);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("user-1", null));
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    static class SampleController {
        @IdempotentRequest(ttlSeconds = 30, required = true)
        public void required() {
        }

        @IdempotentRequest(ttlSeconds = 30, required = false)
        public void optional() {
        }

        public void plain() {
        }
    }

    private HandlerMethod handler(String method) throws NoSuchMethodException {
        return new HandlerMethod(new SampleController(), method);
    }

    private MockHttpServletRequest request(String key) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/ucp/v1/carts");
        if (key != null) {
            request.addHeader("Idempotency-Key", key);
        }
        return request;
    }

    @Test
    void ignoresDisabledInterceptorUnannotatedHandlersAndNonHandlerMethods() throws Exception {
        properties.setEnabled(false);
        assertThat(interceptor.preHandle(request("k"), new MockHttpServletResponse(), handler("required"))).isTrue();
        properties.setEnabled(true);

        assertThat(interceptor.preHandle(request("k"), new MockHttpServletResponse(), handler("plain"))).isTrue();
        assertThat(interceptor.preHandle(request("k"), new MockHttpServletResponse(), new Object())).isTrue();
        verify(redisIdempotencyStore, never()).beginProcessing(anyString(), anyString(), any());
    }

    @Test
    void requiredKeyMissingWritesBadRequestWithoutClaimingSlot() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();

        boolean proceed = interceptor.preHandle(request(null), response, handler("required"));

        assertThat(proceed).isFalse();
        assertThat(response.getStatus()).isEqualTo(400);
        assertThat(response.getContentAsString()).contains("Missing required Idempotency-Key");
        verify(redisIdempotencyStore, never()).beginProcessing(anyString(), anyString(), any());
    }

    @Test
    void optionalKeyMissingLetsRequestThrough() throws Exception {
        assertThat(interceptor.preHandle(request(null), new MockHttpServletResponse(), handler("optional")))
                .isTrue();
        verify(redisIdempotencyStore, never()).find(anyString());
    }

    @Test
    void newKeyClaimsProcessingSlotAndPublishesRequestAttributes() throws Exception {
        when(redisIdempotencyStore.find(anyString())).thenReturn(Optional.empty());
        when(redisIdempotencyStore.beginProcessing(anyString(), anyString(), eq(Duration.ofSeconds(60))))
                .thenReturn(true);
        MockHttpServletRequest request = request("key-1");

        boolean proceed = interceptor.preHandle(request, new MockHttpServletResponse(), handler("required"));

        assertThat(proceed).isTrue();
        ArgumentCaptor<String> key = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> hash = ArgumentCaptor.forClass(String.class);
        verify(redisIdempotencyStore).beginProcessing(key.capture(), hash.capture(), eq(Duration.ofSeconds(60)));
        assertThat(key.getValue())
                .isEqualTo("http:idempotency:POST:/ucp/v1/carts:user-1:key-1");
        assertThat(hash.getValue()).hasSize(64);
        assertThat(request.getAttribute(RequestAttributeKeys.IDEMPOTENCY_ACTIVE)).isEqualTo(true);
        assertThat(request.getAttribute(RequestAttributeKeys.IDEMPOTENCY_KEY)).isEqualTo(key.getValue());
        assertThat(request.getAttribute(RequestAttributeKeys.IDEMPOTENCY_TTL_SECONDS)).isEqualTo(30);
    }

    @Test
    void completedReplayWritesStoredResponseWithoutReexecuting() throws Exception {
        when(redisIdempotencyStore.find(anyString())).thenReturn(Optional.empty());
        when(redisIdempotencyStore.beginProcessing(anyString(), anyString(), eq(Duration.ofSeconds(60))))
                .thenReturn(true);
        MockHttpServletRequest first = request("key-replay");
        interceptor.preHandle(first, new MockHttpServletResponse(), handler("required"));
        ArgumentCaptor<String> firstHash = ArgumentCaptor.forClass(String.class);
        verify(redisIdempotencyStore).beginProcessing(anyString(), firstHash.capture(), any());

        IdempotencyRecord record = IdempotencyRecord.completed(firstHash.getValue(),
                new IdempotencyRecord.StoredHttpResponse(201, "application/json", "{\"ok\":true}"));
        when(redisIdempotencyStore.find(anyString())).thenReturn(Optional.of(record));
        MockHttpServletResponse replay = new MockHttpServletResponse();

        boolean proceed = interceptor.preHandle(request("key-replay"), replay, handler("required"));

        assertThat(proceed).isFalse();
        assertThat(replay.getStatus()).isEqualTo(201);
        assertThat(replay.getContentType()).startsWith("application/json");
        assertThat(replay.getHeader("Idempotent-Replay")).isEqualTo("true");
        assertThat(replay.getContentAsString()).isEqualTo("{\"ok\":true}");
    }

    @Test
    void reusingKeyWithDifferentPayloadOrPrincipalConflicts() throws Exception {
        when(redisIdempotencyStore.find(anyString())).thenReturn(Optional.empty());
        when(redisIdempotencyStore.beginProcessing(anyString(), anyString(), any())).thenReturn(true);
        MockHttpServletRequest first = request("key-1");
        interceptor.preHandle(first, new MockHttpServletResponse(), handler("required"));
        ArgumentCaptor<String> storedHash = ArgumentCaptor.forClass(String.class);
        verify(redisIdempotencyStore).beginProcessing(anyString(), storedHash.capture(), any());

        IdempotencyRecord completed = IdempotencyRecord.completed(storedHash.getValue(),
                new IdempotencyRecord.StoredHttpResponse(200, "application/json", "{}"));
        when(redisIdempotencyStore.find(anyString())).thenReturn(Optional.of(completed));
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("other-user", null));
        MockHttpServletResponse response = new MockHttpServletResponse();

        boolean proceed = interceptor.preHandle(request("key-1"), response, handler("required"));

        assertThat(proceed).isFalse();
        assertThat(response.getStatus()).isEqualTo(409);
        assertThat(response.getContentAsString()).contains("different request payload");
    }

    @Test
    void overlappingProcessingRequestConflicts() throws Exception {
        when(redisIdempotencyStore.find(anyString())).thenReturn(Optional.empty());
        when(redisIdempotencyStore.beginProcessing(anyString(), anyString(), any())).thenReturn(true);
        MockHttpServletRequest first = request("key-busy");
        interceptor.preHandle(first, new MockHttpServletResponse(), handler("required"));
        ArgumentCaptor<String> storedHash = ArgumentCaptor.forClass(String.class);
        verify(redisIdempotencyStore).beginProcessing(anyString(), storedHash.capture(), any());

        when(redisIdempotencyStore.find(anyString())).thenReturn(Optional.of(
                IdempotencyRecord.processing(storedHash.getValue())));
        MockHttpServletResponse response = new MockHttpServletResponse();

        boolean proceed = interceptor.preHandle(request("key-busy"), response, handler("required"));

        assertThat(proceed).isFalse();
        assertThat(response.getStatus()).isEqualTo(409);
        assertThat(response.getContentAsString()).contains("already being processed");
    }

    @Test
    void lostRaceIsResolvedFromRecordOrConflictsWhenMarkerVanished() throws Exception {
        when(redisIdempotencyStore.find(anyString())).thenReturn(Optional.empty());
        when(redisIdempotencyStore.beginProcessing(anyString(), anyString(), any())).thenReturn(false);
        MockHttpServletResponse response = new MockHttpServletResponse();

        boolean proceed = interceptor.preHandle(request("key-race"), response, handler("required"));

        assertThat(proceed).isFalse();
        assertThat(response.getStatus()).isEqualTo(409);
        assertThat(response.getContentAsString()).contains("Unable to acquire idempotency slot");
    }

    @Test
    void afterCompletionDeletesProcessingMarkerOnlyWhenResponseWasNotStored() throws Exception {
        MockHttpServletRequest request = request("key-1");
        request.setAttribute(RequestAttributeKeys.IDEMPOTENCY_ACTIVE, true);
        request.setAttribute(RequestAttributeKeys.IDEMPOTENCY_KEY, "http:idempotency:k");
        interceptor.afterCompletion(request, new MockHttpServletResponse(), null, null);
        verify(redisIdempotencyStore).delete("http:idempotency:k");

        MockHttpServletRequest stored = request("key-2");
        stored.setAttribute(RequestAttributeKeys.IDEMPOTENCY_ACTIVE, true);
        stored.setAttribute(RequestAttributeKeys.IDEMPOTENCY_KEY, "http:idempotency:k2");
        stored.setAttribute(RequestAttributeKeys.IDEMPOTENCY_COMPLETED, true);
        interceptor.afterCompletion(stored, new MockHttpServletResponse(), null, null);
        verify(redisIdempotencyStore, never()).delete("http:idempotency:k2");

        interceptor.afterCompletion(request("key-3"), new MockHttpServletResponse(), null, null);
        verify(redisIdempotencyStore, never()).delete(eq("http:idempotency:null"));
    }
}
