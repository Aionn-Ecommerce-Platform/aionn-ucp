package com.aionn.ucp.infrastructure.webhook;

import com.aionn.ucp.application.dto.event.UcpOrderEvent;
import com.aionn.ucp.application.port.out.UcpCheckoutSessionPort;
import com.aionn.ucp.application.port.out.UcpWebhookEvent;
import com.aionn.ucp.domain.model.UcpCheckoutSession;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;

@Slf4j
@Component
@RequiredArgsConstructor
public class UcpOrderEventListener {

    private static final Map<String, String> STATUS_BY_TYPE = Map.of(
            "order.placed", "PLACED",
            "order.approved", "APPROVED",
            "order.shipped", "SHIPPED",
            "order.completed", "COMPLETED",
            "order.cancelled", "CANCELLED");

    private final UcpCheckoutSessionPort sessionPort;
    private final UcpWebhookDeliveryStore deliveryStore;
    private final Clock clock;

    public void onEvent(UcpOrderEvent event) {
        if (event == null || event.eventType() == null) {
            return;
        }
        String status = STATUS_BY_TYPE.get(event.eventType());
        if (status == null) {
            log.debug("Ignoring unsupported UCP order event type '{}'", event.eventType());
            return;
        }
        Map<String, Object> data = new java.util.LinkedHashMap<>();
        data.put("status", status);
        if (event.payload() != null) {
            data.putAll(event.payload());
        }
        enqueueIfWebhookRegistered(event.eventId(), event.orderId(), event.occurredAt(),
                event.eventType(), data);
    }

    private void enqueueIfWebhookRegistered(String eventId, String orderId, Instant occurredAt,
            String eventType, Map<String, Object> data) {
        if (orderId == null || orderId.isBlank()) {
            return;
        }

        Optional<UcpCheckoutSession> sessionOpt = sessionPort.findByOrderId(orderId);
        if (sessionOpt.isEmpty()) {
            log.trace("No checkout session found for order '{}'; skipping UCP webhook dispatch", orderId);
            return;
        }

        UcpCheckoutSession session = sessionOpt.get();
        String webhookUrl = extractWebhookUrl(session);
        if (webhookUrl == null || webhookUrl.isBlank()) {
            log.trace("Checkout session '{}' has no webhook_url in context; skipping dispatch", session.id());
            return;
        }

        UcpWebhookEvent webhookEvent = new UcpWebhookEvent(
                eventId,
                eventType,
                orderId,
                occurredAt != null ? occurredAt : clock.instant(),
                data);
        deliveryStore.enqueue(webhookUrl, webhookEvent);
    }

    private String extractWebhookUrl(UcpCheckoutSession session) {
        if (session.context() == null) {
            return null;
        }
        Object url = session.context().get("webhook_url");
        return url instanceof String s && !s.isBlank() ? s : null;
    }
}
