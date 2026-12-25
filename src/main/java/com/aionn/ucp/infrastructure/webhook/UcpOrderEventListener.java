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
    private final UcpCheckoutWebhookTargetStore targetStore;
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
        // Every delivery carries the current order entity. If the order is not readable yet the
        // event is not acknowledged: the caller gets an error and retries once the snapshot exists,
        // instead of the event being accepted and silently lost.
        UcpWebhookEvent webhook = events.event(eventId, eventType, orderId, occurredAt)
                .orElseThrow(() -> new IllegalStateException(
                        "Order snapshot for '" + orderId + "' is not available yet; retry the event"));
        deliveryStore.enqueue(target.get(), webhook);
    }

    /**
     * Where the order's events go. The checkout's bound target is authoritative; the first queued
     * delivery and the checkout context are only fallbacks for checkouts created before targets
     * were stored or through an older flow.
     */
    private Optional<String> webhookUrl(String orderId) {
        Optional<UcpCheckoutSession> session = sessionPort.findByOrderId(orderId);
        Optional<String> bound = session.flatMap(s -> targetStore.find(s.id()));
        if (bound.isPresent()) {
            return bound;
        }
        Optional<String> known = deliveryStore.findWebhookUrlForOrder(orderId);
        if (known.isPresent()) {
            return known;
        }
        return session.map(UcpOrderWebhookEvents::contextWebhookUrl);
    }
}
