package com.aionn.ucp.infrastructure.webhook;

import com.aionn.ucp.application.port.out.UcpOrderCreatedNotifierPort;
import com.aionn.ucp.application.port.out.UcpPlatformProfilePort;
import com.aionn.ucp.domain.model.UcpCheckoutSession;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * Sends the "order created" webhook as soon as a checkout places its order. The target is the
 * {@code webhook_url} the completing platform declares for {@code dev.ucp.shopping.order} in its
 * profile (the {@code UCP-Agent} header of the request), or, failing that, one given in the checkout
 * {@code context}. The event is queued first, so a failed or interrupted delivery is retried by the
 * delivery poller.
 */
@Slf4j
@Component
public class UcpOrderWebhookNotifier implements UcpOrderCreatedNotifierPort {

    private static final String HEADER_UCP_AGENT = "UCP-Agent";
    // Keeps the poller off the event while this notifier delivers it; it takes over after a failure.
    private static final Duration POLLER_HOLD = Duration.ofSeconds(30);

    private final UcpOrderWebhookEvents events;
    private final UcpWebhookDeliveryStore store;
    private final UcpWebhookDeliveryScheduler scheduler;
    private final Optional<UcpPlatformProfilePort> profiles;
    private final Clock clock;

    public UcpOrderWebhookNotifier(UcpOrderWebhookEvents events, UcpWebhookDeliveryStore store,
            UcpWebhookDeliveryScheduler scheduler, Optional<UcpPlatformProfilePort> profiles,
            Optional<Clock> clock) {
        this.events = events;
        this.store = store;
        this.scheduler = scheduler;
        this.profiles = profiles;
        this.clock = clock.orElseGet(Clock::systemUTC);
    }

    @Override
    public void orderCreated(UcpCheckoutSession session) {
        if (session == null || session.orderId() == null || session.orderId().isBlank()) {
            return;
        }
        try {
            String target = platformWebhookUrl().orElseGet(() -> UcpOrderWebhookEvents.contextWebhookUrl(session));
            if (target == null) {
                return;
            }
            String orderId = session.orderId();
            Instant now = clock.instant();
            events.event(UcpOrderWebhookEvents.createdEventId(orderId), UcpOrderWebhookEvents.ORDER_CREATED,
                    orderId, now)
                    .filter(event -> store.enqueue(target, event, now.plus(POLLER_HOLD)))
                    .ifPresent(event -> Thread.ofVirtual().name("ucp-webhook-" + orderId)
                            .start(() -> deliver(event.eventId())));
        } catch (RuntimeException ex) {
            log.warn("Could not queue the order-created webhook for order {}: {}", session.orderId(),
                    ex.getMessage());
        }
    }

    private void deliver(String eventId) {
        try {
            scheduler.deliverNow(eventId);
        } catch (RuntimeException ex) {
            log.warn("Immediate delivery of webhook {} failed; the poller retries it: {}", eventId, ex.getMessage());
        }
    }

    private Optional<String> platformWebhookUrl() {
        if (profiles.isEmpty()) {
            return Optional.empty();
        }
        return currentRequest()
                .flatMap(UcpOrderWebhookNotifier::platformProfileUrl)
                .flatMap(profiles.get()::fetch)
                .map(UcpPlatformProfilePort.PlatformProfile::orderWebhookUrl);
    }

    private static Optional<String> platformProfileUrl(HttpServletRequest request) {
        if (request.getAttribute(UcpPlatformProfilePort.REQUEST_ATTRIBUTE) instanceof String profile && !profile.isBlank()) {
            return Optional.of(profile);
        }
        return UcpPlatformProfilePort.profileUrl(request.getHeader(HEADER_UCP_AGENT));
    }

    private static Optional<HttpServletRequest> currentRequest() {
        RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
        return attributes instanceof ServletRequestAttributes servlet
                ? Optional.of(servlet.getRequest())
                : Optional.empty();
    }
}
