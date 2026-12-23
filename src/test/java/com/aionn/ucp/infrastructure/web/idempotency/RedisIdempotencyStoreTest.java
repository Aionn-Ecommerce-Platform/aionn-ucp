package com.aionn.ucp.infrastructure.web.idempotency;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RedisIdempotencyStoreTest {

    @Mock
    private StringRedisTemplate stringRedisTemplate;
    @Mock
    private ValueOperations<String, String> valueOperations;

    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();
    private RedisIdempotencyStore store;

    @BeforeEach
    void setUp() {
        store = new RedisIdempotencyStore(stringRedisTemplate, objectMapper);
    }

    @Test
    void findReturnsEmptyWhenKeyMissingOrBlank() {
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get("k")).thenReturn(null);
        assertThat(store.find("k")).isEmpty();

        when(valueOperations.get("blank")).thenReturn("  ");
        assertThat(store.find("blank")).isEmpty();
    }

    @Test
    void findDeserializesStoredCompletedRecord() throws Exception {
        IdempotencyRecord record = IdempotencyRecord.completed("hash-1",
                new IdempotencyRecord.StoredHttpResponse(201, "application/json", "{\"id\":\"cart-1\"}"));
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get("k")).thenReturn(objectMapper.writeValueAsString(record));

        Optional<IdempotencyRecord> found = store.find("k");

        assertThat(found).isPresent();
        assertThat(found.get().isCompleted()).isTrue();
        assertThat(found.get().requestHash()).isEqualTo("hash-1");
        assertThat(found.get().response().status()).isEqualTo(201);
        assertThat(found.get().response().bodyJson()).isEqualTo("{\"id\":\"cart-1\"}");
    }

    @Test
    void findWrapsCorruptPayloadAndRedisFailures() {
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get("corrupt")).thenReturn("not-json");
        assertThatThrownBy(() -> store.find("corrupt"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Failed to read idempotency record");

        when(valueOperations.get("down")).thenThrow(new RuntimeException("redis down"));
        assertThatThrownBy(() -> store.find("down"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Failed to read idempotency record");
    }

    @Test
    void beginProcessingClaimsSlotOnlyWhenAbsentAndStoresProcessingMarker() {
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.setIfAbsent(eq("k"), anyString(), eq(Duration.ofSeconds(60)))).thenReturn(true);

        boolean acquired = store.beginProcessing("k", "hash-1", Duration.ofSeconds(60));

        assertThat(acquired).isTrue();
        ArgumentCaptor<String> payload = ArgumentCaptor.forClass(String.class);
        verify(valueOperations).setIfAbsent(eq("k"), payload.capture(), eq(Duration.ofSeconds(60)));
        assertThat(payload.getValue()).contains("\"PROCESSING\"").contains("\"hash-1\"");

        when(valueOperations.setIfAbsent(eq("k2"), anyString(), eq(Duration.ofSeconds(60)))).thenReturn(false);
        assertThat(store.beginProcessing("k2", "hash-1", Duration.ofSeconds(60))).isFalse();
    }

    @Test
    void beginProcessingWrapsRedisFailures() {
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.setIfAbsent(eq("k"), anyString(), any(Duration.class)))
                .thenThrow(new RuntimeException("redis down"));

        assertThatThrownBy(() -> store.beginProcessing("k", "hash-1", Duration.ofSeconds(60)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Failed to create idempotency processing marker");
    }

    @Test
    void saveCompletedStoresCompletedRecordAndWrapsFailures() {
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        IdempotencyRecord.StoredHttpResponse response =
                new IdempotencyRecord.StoredHttpResponse(200, "application/json", "{\"ok\":true}");

        store.saveCompleted("k", "hash-1", response, Duration.ofSeconds(120));

        ArgumentCaptor<String> payload = ArgumentCaptor.forClass(String.class);
        verify(valueOperations).set(eq("k"), payload.capture(), eq(Duration.ofSeconds(120)));
        assertThat(payload.getValue()).contains("\"COMPLETED\"").contains("{\\\"ok\\\":true}");

        doThrow(new RuntimeException("redis down"))
                .when(valueOperations).set(eq("k2"), anyString(), eq(Duration.ofSeconds(120)));
        assertThatThrownBy(() -> store.saveCompleted("k2", "hash-1", response, Duration.ofSeconds(120)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Failed to persist idempotency response");
    }

    @Test
    void deleteRemovesKeyAndWrapsFailures() {
        store.delete("k");
        verify(stringRedisTemplate).delete("k");

        when(stringRedisTemplate.delete("k2")).thenThrow(new RuntimeException("redis down"));
        assertThatThrownBy(() -> store.delete("k2"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Failed to delete idempotency key");
    }
}
