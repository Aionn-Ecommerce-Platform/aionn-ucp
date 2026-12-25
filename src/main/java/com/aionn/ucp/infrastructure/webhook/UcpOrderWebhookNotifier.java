package com.aionn.ucp.infrastructure.webhook;

import com.aionn.ucp.application.port.out.UcpOrderCreatedNotifierPort;
import com.aionn.ucp.application.port.out.UcpPlatformProfilePort;
import com.aionn.ucp.application.port.out.UcpWebhookEvent;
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
 * Announces newly placed orders as UCP order event webhooks.
 *
 * <p>The target is chosen once, when the checkout is created, from the {@code webhook_url} the
 * platform declares for {@code dev.ucp.shopping.order} in the profile named by its {@code UCP-Agent}
 * header (or MCP {@code meta}), or else from the checkout {@code context}. It is stored per checkout
 * ({@code ucp_checkout_webhook_targets}) so later requests that read or finish the same checkout
 * cannot redirect its events to another receiver.
 *
 * <p>The created event is queued durably before the completed state is saved, then delivered right
 * away on a virtual thread; if it cannot be queued the exception propagates and completion is not
 * saved, so a retry of Complete Checkout finishes the handoff. Once queued, a failed delivery is
 * retried by the delivery poller.
 */
@Slf4j
@Component
public class UcpOrderWebhookNotifier implements UcpOrderCreatedNotifierPort {

    // Keeps the poller off the event while this notifier delivers it; the poller takes over after
    // a failure, or after this hold if the process stops before the immediate delivery runs.
    private static final Duration POLLER_HOLD = Duration.ofSeconds(30);

    private final UcpOrderWebhookEvents events;
    private final UcpWebhookDeliveryStore store;
    private final UcpCheckoutWebhookTargetStore targets;
    private final UcpWebhookDeliveryScheduler scheduler;
    private final Optional<UcpPlatformProfilePort> profiles;
    private final Clock clock;

    public UcpOrderWebhookNotifier(UcpOrderWebhookEvents events, UcpWebhookDeliveryStore store,
            UcpCheckoutWebhookTargetStore targets, UcpWebhookDeliveryScheduler scheduler,
            Optional<UcpPlatformProfilePort> profiles, Optional<Clock> clock) {
        this.events = events;
        this.store = store;
        this.targets = targets;
        this.scheduler = scheduler;
        this.profiles = profiles;
        this.clock = clock.orElseGet(Clock::systemUTC);
    }

    @Override
    public void bindWebhookTarget(UcpCheckoutSession session) {
        if (session == null || session.id() == null || session.id().isBlank()) {
            return;
        }
        try {
            resolveTarget(session).ifPresent(url -> targets.recordIfAbsent(session.id(), url));
        } catch (RuntimeException ex) {
            // Binding is best effort; the completion path binds from its own request if this failed.
            log.warn("Could not bind a webhook target to checkout {}: {}", session.id(), ex.getMessage());
        }
    }

    @Override
    public void orderCreated(UcpCheckoutSession completedSession) {
        if (completedSession == null || completedSession.orderId() == null
                || completedSession.orderId().isBlank()) {
            return;
        }
        String orderId = completedSession.orderId();
        String target = boundTarget(completedSession);
        if (target == null) {
            return;
        }
        Instant now = clock.instant();
        // The body is the full order entity; without it there is nothing valid to queue or retry.
        // The session is not marked completed yet, so the checkout id is passed explicitly for the
        // order entity's checkout_id.
        UcpWebhookEvent event = events.event(UcpOrderWebhookEvents.createdEventId(orderId),
                UcpOrderWebhookEvents.ORDER_CREATED, orderId, now, completedSession.id())
                .orElseThrow(() -> new IllegalStateException(
                        "Order " + orderId + " is not readable yet; retry to announce it"));
        if (store.enqueue(target, event, now.plus(POLLER_HOLD))) {
            Thread.ofVirtual().name("ucp-webhook-" + orderId).start(() -> deliver(event.eventId()));
        }
    }

    /** The stored target, or one resolved from this request and stored now (first writer wins). */
    private String boundTarget(UcpCheckoutSession session) {
        Optional<String> stored = targets.find(session.id());
        if (stored.isPresent()) {
            return stored.get();
        }
        Optional<String> resolved = resolveTarget(session);
        resolved.ifPresent(url -> targets.recordIfAbsent(session.id(), url));
        return resolved.orElse(null);
    }

    private Optional<String> resolveTarget(UcpCheckoutSession session) {
        Optional<String> platform = profiles.flatMap(port -> currentRequest()
                .flatMap(UcpOrderWebhookNotifier::platformProfileUrl)
                .flatMap(port::fetch)
                .map(UcpPlatformProfilePort.PlatformProfile::orderWebhookUrl));
        return platform.or(() -> Optional.ofNullable(UcpOrderWebhookEvents.contextWebhookUrl(session)));
    }

    private void deliver(String eventId) {
        try {
            scheduler.deliverNow(eventId);
        } catch (RuntimeException ex) {
            log.warn("Immediate delivery of webhook {} failed; the poller retries it: {}", eventId, ex.getMessage());
        }
    }

    private static Optional<String> platformProfileUrl(HttpServletRequest request) {
        if (request.getAttribute(UcpPlatformProfilePort.REQUEST_ATTRIBUTE) instanceof String profile
                && !profile.isBlank()) {
            return Optional.of(profile);
        }
        return UcpPlatformProfilePort.profileUrl(request.getHeader("UCP-Agent"));
    }

    private static Optional<HttpServletRequest> currentRequest() {
        RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
        return attributes instanceof ServletRequestAttributes servlet
                ? Optional.of(servlet.getRequest())
                : Optional.empty();
    }
}
