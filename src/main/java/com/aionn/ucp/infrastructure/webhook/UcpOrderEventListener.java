package com.aionn.ucp.infrastructure.webhook;

import com.aionn.ucp.application.dto.event.UcpOrderEvent;
import com.aionn.ucp.application.port.out.UcpCheckoutSessionPort;
import com.aionn.ucp.application.port.out.UcpWebhookEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;

/**
 * Turns order lifecycle events from the commerce platform into order event webhooks for the
 * platform that placed the order. Each delivery is the full current order entity.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class UcpOrderEventListener {

    static final String ORDER_PLACED = "order.placed";
    private static final Set<String> SUPPORTED_TYPES = Set.of(
            ORDER_PLACED, "order.approved", "order.shipped", "order.completed", "order.cancelled");

    private final UcpCheckoutSessionPort sessionPort;
    private final UcpWebhookDeliveryStore deliveryStore;
    private final UcpOrderWebhookEvents events;
    private final Clock clock;

    public void onEvent(UcpOrderEvent event) {
        if (event == null || event.eventType() == null) {
            return;
        }
        if (!SUPPORTED_TYPES.contains(event.eventType())) {
            log.debug("Ignoring unsupported UCP order event type '{}'", event.eventType());
            return;
        }
        String orderId = event.orderId();
        if (orderId == null || orderId.isBlank()) {
            return;
        }
        Optional<String> target = webhookUrl(orderId);
        if (target.isEmpty()) {
            log.trace("Order '{}' has no webhook target; skipping UCP webhook dispatch", orderId);
            return;
        }
        // "Placed" is the order-created event the checkout completion may already have queued; the
        // shared id lets the store keep a single delivery for it.
        boolean placed = ORDER_PLACED.equals(event.eventType());
        String eventId = placed ? UcpOrderWebhookEvents.createdEventId(orderId) : event.eventId();
        String eventType = placed ? UcpOrderWebhookEvents.ORDER_CREATED : event.eventType();
        Instant occurredAt = event.occurredAt() != null ? event.occurredAt() : clock.instant();
        Optional<UcpWebhookEvent> webhook = events.event(eventId, eventType, orderId, occurredAt);
        if (webhook.isEmpty()) {
            log.debug("Order '{}' not found; skipping UCP webhook dispatch", orderId);
            return;
        }
        deliveryStore.enqueue(target.get(), webhook.get());
    }

    private Optional<String> webhookUrl(String orderId) {
        Optional<String> known = deliveryStore.findWebhookUrlForOrder(orderId);
        if (known.isPresent()) {
            return known;
        }
        return sessionPort.findByOrderId(orderId)
                .map(UcpOrderWebhookEvents::contextWebhookUrl);
    }
}
