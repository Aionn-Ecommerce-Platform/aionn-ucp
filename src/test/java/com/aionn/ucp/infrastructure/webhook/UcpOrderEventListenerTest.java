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
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class UcpOrderEventListenerTest {

    private static final String WEBHOOK_URL = "https://agent.example/webhooks";

    @Mock
    private UcpCheckoutSessionPort sessionPort;

    @Mock
    private UcpWebhookDeliveryStore deliveryStore;

    @Mock
    private UcpCheckoutWebhookTargetStore targetStore;

    @Mock
    private UcpOrderWebhookEvents events;

    private UcpOrderEventListener listener;
    private final Instant now = Instant.parse("2026-09-19T10:00:00Z");

    @BeforeEach
    void setUp() {
        Clock clock = Clock.fixed(now, ZoneId.of("UTC"));
        listener = new UcpOrderEventListener(sessionPort, deliveryStore, targetStore, events, clock);
        when(targetStore.find(anyString())).thenReturn(Optional.empty());
        when(deliveryStore.findWebhookUrlForOrder(anyString())).thenReturn(Optional.empty());
        when(events.event(anyString(), anyString(), anyString(), any(Instant.class)))
                .thenAnswer(inv -> Optional.of(new UcpWebhookEvent(inv.getArgument(0), inv.getArgument(1),
                        inv.getArgument(2), inv.getArgument(3), Map.of("id", inv.getArgument(2)))));
    }

    private UcpCheckoutSession sampleSession(String orderId, String webhookUrl) {
        Map<String, Object> context = webhookUrl != null ? Map.of("webhook_url", webhookUrl) : Map.of();
        return new UcpCheckoutSession(
                "chk_1", "user_1", null, "completed", "VND", Map.of(),
                Map.of(), context, orderId, now, now, now.plusSeconds(3600));
    }

    @Test
    void orderPlacedIsTheOrderCreatedEventWithItsFixedId() {
        String orderId = "ord_100";
        when(sessionPort.findByOrderId(orderId)).thenReturn(Optional.of(sampleSession(orderId, WEBHOOK_URL)));

        listener.onEvent(new UcpOrderEvent("evt_1", "order.placed", orderId, now,
                Map.of("total_amount", 50000, "currency", "VND")));

        ArgumentCaptor<UcpWebhookEvent> captor = ArgumentCaptor.forClass(UcpWebhookEvent.class);
        verify(deliveryStore).enqueue(eq(WEBHOOK_URL), captor.capture());
        UcpWebhookEvent dispatched = captor.getValue();
        // Shares the id the checkout completion uses, so the store keeps one delivery.
        assertThat(dispatched.eventId()).isEqualTo(UcpOrderWebhookEvents.createdEventId(orderId));
        assertThat(dispatched.eventType()).isEqualTo(UcpOrderWebhookEvents.ORDER_CREATED);
        assertThat(dispatched.orderId()).isEqualTo(orderId);
        assertThat(dispatched.occurredAt()).isEqualTo(now);
    }

    @Test
    void laterEventsCarryTheFullOrderEntity() {
        String orderId = "ord_200";
        when(sessionPort.findByOrderId(orderId)).thenReturn(Optional.of(sampleSession(orderId, WEBHOOK_URL)));

        listener.onEvent(new UcpOrderEvent("evt_2", "order.shipped", orderId, now,
                Map.of("shipment_id", "shipment_99")));

        ArgumentCaptor<UcpWebhookEvent> captor = ArgumentCaptor.forClass(UcpWebhookEvent.class);
        verify(deliveryStore).enqueue(eq(WEBHOOK_URL), captor.capture());
        assertThat(captor.getValue().eventId()).isEqualTo("evt_2");
        assertThat(captor.getValue().eventType()).isEqualTo("order.shipped");
        assertThat(captor.getValue().data()).containsEntry("id", orderId);
    }

    @Test
    void theCheckoutsBoundTargetIsAuthoritative() {
        String orderId = "ord_350";
        String bound = "https://bound.example/orders/events";
        when(sessionPort.findByOrderId(orderId)).thenReturn(Optional.of(sampleSession(orderId, WEBHOOK_URL)));
        when(targetStore.find("chk_1")).thenReturn(Optional.of(bound));
        when(deliveryStore.findWebhookUrlForOrder(orderId)).thenReturn(Optional.of("https://stale.example/hook"));

        listener.onEvent(new UcpOrderEvent("evt_35", "order.shipped", orderId, now, Map.of()));

        verify(deliveryStore).enqueue(eq(bound), any(UcpWebhookEvent.class));
        verify(deliveryStore, never()).findWebhookUrlForOrder(orderId);
    }

    @Test
    void sendsLaterEventsWhereTheOrdersFirstEventWentWhenNoTargetIsBound() {
        String orderId = "ord_300";
        String platformUrl = "https://platform.example/orders/events";
        when(sessionPort.findByOrderId(orderId)).thenReturn(Optional.of(sampleSession(orderId, WEBHOOK_URL)));
        when(deliveryStore.findWebhookUrlForOrder(orderId)).thenReturn(Optional.of(platformUrl));

        listener.onEvent(new UcpOrderEvent("evt_3", "order.completed", orderId, now, Map.of()));

        verify(deliveryStore).enqueue(eq(platformUrl), any(UcpWebhookEvent.class));
    }

    @Test
    void cancelledAndApprovedEventsAreDelivered() {
        String orderId = "ord_400";
        when(sessionPort.findByOrderId(orderId)).thenReturn(Optional.of(sampleSession(orderId, WEBHOOK_URL)));

        listener.onEvent(new UcpOrderEvent("evt_4", "order.cancelled", orderId, now, Map.of()));
        listener.onEvent(new UcpOrderEvent("evt_5", "order.approved", orderId, now, Map.of()));

        ArgumentCaptor<UcpWebhookEvent> captor = ArgumentCaptor.forClass(UcpWebhookEvent.class);
        verify(deliveryStore, org.mockito.Mockito.times(2)).enqueue(eq(WEBHOOK_URL), captor.capture());
        assertThat(captor.getAllValues()).extracting(UcpWebhookEvent::eventType)
                .containsExactly("order.cancelled", "order.approved");
    }

    @Test
    void skipsUnsupportedEventsUnknownOrdersAndOrdersWithoutTarget() {
        listener.onEvent(new UcpOrderEvent("evt_u", "order.refunded", "ord_x", now, Map.of()));

        when(sessionPort.findByOrderId("ord_missing")).thenReturn(Optional.empty());
        listener.onEvent(new UcpOrderEvent("evt_x", "order.completed", "ord_missing", now, Map.of()));

        when(sessionPort.findByOrderId("ord_no_webhook"))
                .thenReturn(Optional.of(sampleSession("ord_no_webhook", null)));
        listener.onEvent(new UcpOrderEvent("evt_y", "order.completed", "ord_no_webhook", now, Map.of()));

        verify(deliveryStore, never()).enqueue(any(), any());
    }

    @Test
    void anUnreadableOrderSnapshotIsNotAcknowledgedSoTheEventCanBeRetried() {
        String orderId = "ord_late";
        when(sessionPort.findByOrderId(orderId)).thenReturn(Optional.of(sampleSession(orderId, WEBHOOK_URL)));
        when(events.event(eq("evt_z"), anyString(), eq(orderId), any(Instant.class))).thenReturn(Optional.empty());

        assertThatThrownBy(() -> listener.onEvent(
                new UcpOrderEvent("evt_z", "order.completed", orderId, now, Map.of())))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(orderId);
        verify(deliveryStore, never()).enqueue(any(), any());
    }
}
