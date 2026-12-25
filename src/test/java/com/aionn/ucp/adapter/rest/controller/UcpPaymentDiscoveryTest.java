package com.aionn.ucp.adapter.rest.controller;

import com.aionn.ucp.application.UcpPaymentHandlers;
import com.aionn.ucp.infrastructure.config.UcpProperties;
import com.aionn.ucp.infrastructure.schema.PinnedBusinessProfileValidator;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class UcpPaymentDiscoveryTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void discoveryAdvertisesStripeTokenizerHandlerAndDiscountExtension() {
        UcpProperties properties = new UcpProperties(
                "2026-08-25",
                "https://tuantranpro.id.vn/ucp/v1",
                "Aionn Commerce",
                Set.of("https://ucp.dev/schemas/"),
                true,
                new UcpProperties.Capabilities(true, true, true, true, true),
                "",
                "VND",
                "",
                "",
                "",
                "test");
        DiscoveryController controller = new DiscoveryController(new PinnedBusinessProfileValidator(), properties);
        ObjectNode profile = mapper.valueToTree(controller.getProfile());

        assertThat(profile.at("/ucp/payment_handlers/" + UcpPaymentHandlers.STRIPE_HANDLER_KEY).isArray()).isTrue();
        assertThat(profile.at("/ucp/payment_handlers/" + UcpPaymentHandlers.STRIPE_HANDLER_KEY + "/0/id").asText())
                .isEqualTo(UcpPaymentHandlers.STRIPE_HANDLER_ID);
        assertThat(profile.at("/ucp/payment_handlers/" + UcpPaymentHandlers.STRIPE_HANDLER_KEY + "/0/config/provider")
                .asText()).isEqualTo("stripe");
        assertThat(profile.at("/ucp/payment_handlers/" + UcpPaymentHandlers.COD_HANDLER_KEY).isArray()).isTrue();
        assertThat(profile.at("/ucp/payment_handlers/" + UcpPaymentHandlers.COD_HANDLER_KEY + "/0/id").asText())
                .isEqualTo(UcpPaymentHandlers.COD_HANDLER_ID);
        assertThat(profile.at("/ucp/payment_handlers/" + UcpPaymentHandlers.COD_HANDLER_KEY + "/0/config/provider")
                .asText()).isEqualTo("cod");
        assertThat(profile.at("/ucp/payment_handlers/" + UcpPaymentHandlers.COD_HANDLER_KEY + "/0/schema").asText())
                .isEqualTo(UcpPaymentHandlers.COD_SCHEMA_URL);
        assertThat(profile.at("/ucp/payment_handlers/" + UcpPaymentHandlers.VNPAY_HANDLER_KEY).isArray()).isTrue();
        assertThat(profile.at("/ucp/payment_handlers/" + UcpPaymentHandlers.VNPAY_HANDLER_KEY + "/0/id").asText())
                .isEqualTo(UcpPaymentHandlers.VNPAY_HANDLER_ID);
        assertThat(profile.at("/ucp/payment_handlers/" + UcpPaymentHandlers.VNPAY_HANDLER_KEY + "/0/config/provider")
                .asText()).isEqualTo("vnpay");
        assertThat(profile.at("/ucp/payment_handlers/" + UcpPaymentHandlers.VNPAY_HANDLER_KEY + "/0/schema").asText())
                .isEqualTo(UcpPaymentHandlers.VNPAY_SCHEMA_URL);
        assertThat(profile.at("/ucp/payment_handlers/" + UcpPaymentHandlers.VNPAY_HANDLER_KEY
                + "/0/available_instruments/0/type").asText()).isEqualTo("bank");
        assertThat(profile.at("/ucp/payment_handlers/" + UcpPaymentHandlers.STRIPE_HANDLER_KEY + "/0/version").asText())
                .isEqualTo("2026-08-25");
        assertThat(profile.at("/ucp/services/dev.ucp.shopping/0/transport").asText()).isEqualTo("rest");
        assertThat(profile.at("/ucp/services/dev.ucp.shopping/1/transport").asText()).isEqualTo("mcp");
        assertThat(profile.at("/ucp/services/dev.ucp.shopping/1/endpoint").asText())
                .isEqualTo("https://tuantranpro.id.vn/ucp/mcp");
        assertThat(profile.at("/ucp/services/dev.ucp.shopping/1/version").asText()).isEqualTo("2026-08-25");
        assertThat(profile.at("/ucp/capabilities/dev.ucp.shopping.discount/0/schema").asText())
                .isEqualTo("https://ucp.dev/2026-08-25/schemas/shopping/discount.json");
        assertThat(profile.at("/ucp/capabilities/dev.ucp.shopping.checkout/0/schema").asText())
                .isEqualTo("https://ucp.dev/2026-08-25/schemas/shopping/checkout.json");
        assertThat(profile.at("/ucp/capabilities/dev.ucp.common.payment.authentication/0/extends").asText())
                .isEqualTo("dev.ucp.shopping.checkout");
        assertThat(profile.at("/ucp/capabilities/dev.ucp.common.payment.authentication/0/schema").asText())
                .isEqualTo("https://ucp.dev/2026-08-25/schemas/common/payment_authentication.json");
    }

    @Test
    void checkoutRegistryUsesTheConfiguredStripeEnvironment() {
        ObjectNode metadata = mapper.valueToTree(
                com.aionn.ucp.adapter.rest.dto.cart.UcpResponseMetadata.checkoutSuccess("2026-08-25", "live"));

        assertThat(metadata.at("/payment_handlers/" + UcpPaymentHandlers.STRIPE_HANDLER_KEY
                + "/0/config/environment").asText()).isEqualTo("live");
        assertThat(metadata.at("/payment_handlers/" + UcpPaymentHandlers.STRIPE_HANDLER_KEY
                + "/0/config/provider").asText()).isEqualTo("stripe");
    }
}
