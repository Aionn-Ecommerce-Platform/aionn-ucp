package com.aionn.ucp.infrastructure.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Access and payment policies of the UCP business ({@code aionn.ucp.policy.*}).
 *
 * @param guestAccess        let platforms that present no credential shop as guests (carts,
 *                           checkouts and the orders they place). The cart and checkout OAuth scopes
 *                           then stop gating those operations in {@code config.scopes}, as in the
 *                           specification's B2C example. Off by default: every protected request
 *                           needs a credential and anonymous MCP clients receive the OAuth challenge
 *                           that starts identity linking.
 * @param mockPaymentHandler advertise and accept the UCP sample {@code dev.mock.payment_handler}
 *                           ({@code mock_payment_handler}): {@code success_token} places the order
 *                           without charging, {@code fail_token} is declined. For conformance runs
 *                           only; never enable it where real orders are taken.
 * @param allowPrivateCallbackHosts let the business call internal hosts (loopback, private
 *                           networks, {@code host.docker.internal}) for platform profiles and
 *                           webhooks. Only for a local test bench whose platform runs on the same
 *                           machine; off by default so a platform cannot aim the business at its
 *                           own network.
 */
@ConfigurationProperties(prefix = "aionn.ucp.policy")
public record UcpPolicyProperties(
        @DefaultValue("false") boolean guestAccess,
        @DefaultValue("false") boolean mockPaymentHandler,
        @DefaultValue("false") boolean allowPrivateCallbackHosts) {

    @ConstructorBinding
    public UcpPolicyProperties {
    }

    public UcpPolicyProperties(boolean guestAccess, boolean mockPaymentHandler) {
        this(guestAccess, mockPaymentHandler, false);
    }

    public static UcpPolicyProperties defaults() {
        return new UcpPolicyProperties(false, false, false);
    }
}
