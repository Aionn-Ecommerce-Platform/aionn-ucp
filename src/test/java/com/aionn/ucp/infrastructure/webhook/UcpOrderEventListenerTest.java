package com.aionn.ucp.infrastructure.webhook;

import com.aionn.ucp.application.dto.event.UcpOrderEvent;
import com.aionn.ucp.application.port.out.UcpCheckoutSessionPort;
import com.aionn.ucp.application.port.out.UcpWebhookEvent;
import com.aionn.ucp.domain.model.UcpCheckoutSession;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class UcpOrderEventListenerTest {

    @Mock
    private UcpCheckoutSessionPort sessionPort;

    @Mock
    private UcpWebhookDeliveryStore deliveryStore;

    private UcpOrderEventListener listener;
    private final Instant now = Instant.parse("2026-09-19T10:00:00Z");

    @BeforeEach
    void setUp() {
        Clock clock = Clock.fixed(now, ZoneId.of("UTC"));
        listener = new UcpOrderEventListener(sessionPort, deliveryStore, clock);
    }

    private UcpCheckoutSession sampleSession(String orderId, String webhookUrl) {
        Map<String, Object> context = webhookUrl != null ? Map.of("webhook_url", webhookUrl) : Map.of();
        return new UcpCheckoutSession(
                "chk_1", "user_1", null, "completed", "VND", Map.of(),
                Map.of(), context, orderId, now, now, now.plusSeconds(3600));
    }

    @Test
    void orderPlacedDispatchesWebhookWhenRegistered() {
        String orderId = "ord_100";
        String webhookUrl = "https://agent.example/webhooks";
        when(sessionPort.findByOrderId(orderId)).thenReturn(Optional.of(sampleSession(orderId, webhookUrl)));

        listener.onEvent(new UcpOrderEvent("evt_1", "order.placed", orderId, now,
                Map.of("total_amount", 50000, "currency", "VND")));

        ArgumentCaptor<UcpWebhookEvent> captor = ArgumentCaptor.forClass(UcpWebhookEvent.class);
        verify(deliveryStore).enqueue(eq(webhookUrl), captor.capture());

        UcpWebhookEvent dispatched = captor.getValue();
        assertThat(dispatched.eventType()).isEqualTo("order.placed");
        assertThat(dispatched.orderId()).isEqualTo(orderId);
        assertThat(dispatched.eventId()).isEqualTo("evt_1");
        assertThat(dispatched.occurredAt()).isEqualTo(now);
    }

    @Test
    void orderShippedDispatchesWebhookWhenRegistered() {
        String orderId = "ord_200";
        String webhookUrl = "https://agent.example/webhooks";
        when(sessionPort.findByOrderId(orderId)).thenReturn(Optional.of(sampleSession(orderId, webhookUrl)));

        listener.onEvent(new UcpOrderEvent("evt_2", "order.shipped", orderId, now,
                Map.of("shipment_id", "shipment_99")));

        ArgumentCaptor<UcpWebhookEvent> captor = ArgumentCaptor.forClass(UcpWebhookEvent.class);
        verify(deliveryStore).enqueue(eq(webhookUrl), captor.capture());

        UcpWebhookEvent dispatched = captor.getValue();
        assertThat(dispatched.eventType()).isEqualTo("order.shipped");
        assertThat(dispatched.data()).containsEntry("shipment_id", "shipment_99");
    }

    @Test
    void orderCompletedDispatchesWebhookWhenRegistered() {
        String orderId = "ord_300";
        String webhookUrl = "https://agent.example/webhooks";
        when(sessionPort.findByOrderId(orderId)).thenReturn(Optional.of(sampleSession(orderId, webhookUrl)));

        listener.onEvent(new UcpOrderEvent("evt_3", "order.completed", orderId, now, Map.of()));

        ArgumentCaptor<UcpWebhookEvent> captor = ArgumentCaptor.forClass(UcpWebhookEvent.class);
        verify(deliveryStore).enqueue(eq(webhookUrl), captor.capture());
        assertThat(captor.getValue().eventType()).isEqualTo("order.completed");
    }

    @Test
    void orderCancelledDispatchesWebhookWhenRegistered() {
        String orderId = "ord_400";
        String webhookUrl = "https://agent.example/webhooks";
        when(sessionPort.findByOrderId(orderId)).thenReturn(Optional.of(sampleSession(orderId, webhookUrl)));

        listener.onEvent(new UcpOrderEvent("evt_4", "order.cancelled", orderId, now,
                Map.of("reason_code", "USER_CANCELLED", "reason", "Changed mind")));

        ArgumentCaptor<UcpWebhookEvent> captor = ArgumentCaptor.forClass(UcpWebhookEvent.class);
        verify(deliveryStore).enqueue(eq(webhookUrl), captor.capture());
        assertThat(captor.getValue().eventType()).isEqualTo("order.cancelled");
        assertThat(captor.getValue().data()).containsEntry("reason_code", "USER_CANCELLED");
    }

    @Test
    void orderApprovedDispatchesWebhookWhenRegistered() {
        String orderId = "ord_500";
        String webhookUrl = "https://agent.example/webhooks";
        when(sessionPort.findByOrderId(orderId)).thenReturn(Optional.of(sampleSession(orderId, webhookUrl)));

        listener.onEvent(new UcpOrderEvent("evt_5", "order.approved", orderId, now,
                Map.of("payment_id", "pay_1")));

        verify(deliveryStore).enqueue(eq(webhookUrl), any(UcpWebhookEvent.class));
    }

    @Test
    void skipsDispatchWhenNoSessionFoundOrNoWebhookUrl() {
        when(sessionPort.findByOrderId("ord_missing")).thenReturn(Optional.empty());
        listener.onEvent(new UcpOrderEvent("evt_x", "order.completed", "ord_missing", now, Map.of()));
        verify(deliveryStore, never()).enqueue(any(), any());

        when(sessionPort.findByOrderId("ord_no_webhook"))
                .thenReturn(Optional.of(sampleSession("ord_no_webhook", null)));
        listener.onEvent(new UcpOrderEvent("evt_y", "order.completed", "ord_no_webhook", now, Map.of()));
        verify(deliveryStore, never()).enqueue(any(), any());
    }
}
