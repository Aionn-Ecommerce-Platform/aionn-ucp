package com.aionn.ucp.infrastructure.webhook;

import com.aionn.ucp.application.order.UcpOrderApplicationService;
import com.aionn.ucp.application.port.out.UcpWebhookEvent;
import com.aionn.ucp.domain.model.UcpCheckoutSession;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * Builds order event webhooks. Every delivery carries the full order entity as Get Order returns it
 * (order.md Events: current-state snapshots, never deltas), and the "order created" event has one
 * id per order however many paths announce it, so it is queued and delivered once.
 */
@Component
@RequiredArgsConstructor
class UcpOrderWebhookEvents {

    static final String ORDER_CREATED = "order.created";
    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {
    };

    private final UcpOrderApplicationService orderService;
    private final ObjectMapper objectMapper;

    static String createdEventId(String orderId) {
        return "evt_order_created_" + orderId;
    }

    Optional<UcpWebhookEvent> event(String eventId, String eventType, String orderId, Instant occurredAt) {
        return event(eventId, eventType, orderId, occurredAt, null);
    }

    /** @param checkoutIdOverride the checkout id when the session does not carry the order id yet */
    Optional<UcpWebhookEvent> event(String eventId, String eventType, String orderId, Instant occurredAt,
            String checkoutIdOverride) {
        return orderService.orderForEvent(orderId, checkoutIdOverride)
                .map(order -> objectMapper.convertValue(order, MAP))
                .map(order -> new UcpWebhookEvent(eventId, eventType, orderId, occurredAt, order));
    }

    /** A webhook URL the platform put in the checkout {@code context}, the older way to ask for events. */
    static String contextWebhookUrl(UcpCheckoutSession session) {
        if (session == null || session.context() == null) {
            return null;
        }
        Object url = session.context().get("webhook_url");
        return url instanceof String s && !s.isBlank() ? s : null;
    }
}
