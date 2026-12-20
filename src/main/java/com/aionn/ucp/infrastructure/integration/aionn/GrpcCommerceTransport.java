package com.aionn.ucp.infrastructure.integration.aionn;

import com.aionn.ucp.application.port.out.commerce.AddressLookupPort;
import com.aionn.ucp.application.port.out.commerce.AgentCredentialPort;
import com.aionn.ucp.application.port.out.commerce.CartOperationsPort;
import com.aionn.ucp.application.port.out.commerce.CatalogQueryPort;
import com.aionn.ucp.application.port.out.commerce.CheckoutQuotePort;
import com.aionn.ucp.application.port.out.commerce.OrderPlacementPort;
import com.aionn.ucp.application.port.out.commerce.OrderSnapshotQueryPort;
import com.aionn.ucp.application.port.out.commerce.PaymentInitiationPort;
import com.aionn.ucp.application.port.out.commerce.PricingQueryPort;
import com.aionn.ucp.application.port.out.commerce.SavedPaymentMethodQueryPort;
import com.aionn.ucp.application.port.out.commerce.VoucherWalletQueryPort;
import com.aionn.ucp.commerce.v1.ApplyCartVoucherRequest;
import com.aionn.ucp.commerce.v1.ApplyCartVouchersRequest;
import com.aionn.ucp.commerce.v1.AuthenticateAgentRequest;
import com.aionn.ucp.commerce.v1.AuthenticateBuyerRequest;
import com.aionn.ucp.commerce.v1.AuthenticatedUser;
import com.aionn.ucp.commerce.v1.CancelPendingPaymentsRequest;
import com.aionn.ucp.commerce.v1.CartSnapshot;
import com.aionn.ucp.commerce.v1.CatalogLookupResult;
import com.aionn.ucp.commerce.v1.CatalogSearchRequest;
import com.aionn.ucp.commerce.v1.CatalogSearchResponse;
import com.aionn.ucp.commerce.v1.CheckoutQuote;
import com.aionn.ucp.commerce.v1.CheckoutQuoteRequest;
import com.aionn.ucp.commerce.v1.ClearCartRequest;
import com.aionn.ucp.commerce.v1.FindCartRequest;
import com.aionn.ucp.commerce.v1.FindCatalogRequest;
import com.aionn.ucp.commerce.v1.FindOrderRequest;
import com.aionn.ucp.commerce.v1.HasRoleRequest;
import com.aionn.ucp.commerce.v1.HasRoleResponse;
import com.aionn.ucp.commerce.v1.InitiateRedirectPaymentRequest;
import com.aionn.ucp.commerce.v1.InitiateSavedPaymentRequest;
import com.aionn.ucp.commerce.v1.ListSavedPaymentMethodsRequest;
import com.aionn.ucp.commerce.v1.ListSavedPaymentMethodsResponse;
import com.aionn.ucp.commerce.v1.ListUserVouchersRequest;
import com.aionn.ucp.commerce.v1.LookupCatalogRequest;
import com.aionn.ucp.commerce.v1.PaymentResult;
import com.aionn.ucp.commerce.v1.PlaceOrderRequest;
import com.aionn.ucp.commerce.v1.PlacedOrder;
import com.aionn.ucp.commerce.v1.ResolveAddressRequest;
import com.aionn.ucp.commerce.v1.ResolvePricingRequest;
import com.aionn.ucp.commerce.v1.ResolvePricingResponse;
import com.aionn.ucp.commerce.v1.SaveCartRequest;
import com.aionn.ucp.commerce.v1.SyncPaymentRequest;
import com.aionn.ucp.commerce.v1.UcpCommerceServiceGrpc;
import com.aionn.ucp.commerce.v1.VoucherPage;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.protobuf.Message;
import com.google.protobuf.MessageOrBuilder;
import com.google.protobuf.util.JsonFormat;
import io.grpc.ManagedChannel;
import io.grpc.Metadata;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.MetadataUtils;
import io.opentelemetry.api.OpenTelemetry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientResponseException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

@Slf4j
public class GrpcCommerceTransport implements CommerceTransport, AutoCloseable {

    private static final Metadata.Key<String> INTERNAL_TOKEN =
            Metadata.Key.of("x-internal-token", Metadata.ASCII_STRING_MARSHALLER);
    private static final Metadata.Key<String> HTTP_STATUS =
            Metadata.Key.of("http-status", Metadata.ASCII_STRING_MARSHALLER);

    private final ManagedChannel channel;
    private final UcpCommerceServiceGrpc.UcpCommerceServiceBlockingStub stub;
    private final ObjectMapper objectMapper;
    private final CommerceClientProperties properties;
    private final OpenTelemetry openTelemetry;
    private final JsonFormat.Parser protoParser = JsonFormat.parser().ignoringUnknownFields();
    private final JsonFormat.Printer protoPrinter = JsonFormat.printer().omittingInsignificantWhitespace();

    public GrpcCommerceTransport(
            ManagedChannel channel,
            UcpCommerceServiceGrpc.UcpCommerceServiceBlockingStub stub,
            ObjectMapper objectMapper,
            CommerceClientProperties properties) {
        this(channel, stub, objectMapper, properties, OpenTelemetry.noop());
    }

    public GrpcCommerceTransport(
            ManagedChannel channel,
            UcpCommerceServiceGrpc.UcpCommerceServiceBlockingStub stub,
            ObjectMapper objectMapper,
            CommerceClientProperties properties,
            OpenTelemetry openTelemetry) {
        this.channel = channel;
        this.stub = stub;
        this.objectMapper = objectMapper;
        this.properties = properties;
        this.openTelemetry = openTelemetry == null ? OpenTelemetry.noop() : openTelemetry;
    }

    @Override
    public List<CatalogQueryPort.ProductView> search(CatalogQueryPort.SearchCriteria criteria) {
        CatalogSearchRequest request = parse(criteria, CatalogSearchRequest.newBuilder());
        CatalogSearchResponse response = call("SearchCatalog", () -> stub().searchCatalog(request));
        return extractList(response, "products", CatalogQueryPort.ProductView.class);
    }

    @Override
    public Optional<CatalogQueryPort.ProductView> findCatalog(String id) {
        FindCatalogRequest request = FindCatalogRequest.newBuilder().setId(id).build();
        return optionalCall("FindCatalog", () -> stub().findCatalog(request),
                CatalogQueryPort.ProductView.class, 404);
    }

    @Override
    public CatalogQueryPort.LookupResult lookup(List<String> ids) {
        LookupCatalogRequest request = LookupCatalogRequest.newBuilder().addAllIds(ids).build();
        CatalogLookupResult response = call("LookupCatalog", () -> stub().lookupCatalog(request));
        JsonNode node = jsonNode(response);
        JsonNode productsNode = node.get("products");
        List<CatalogQueryPort.ProductView> products = productsNode == null || !productsNode.isArray()
                ? List.of()
                : readValue(productsNode, listType(CatalogQueryPort.ProductView.class));
        JsonNode notFoundNode = node.get("notFound");
        List<String> notFound = notFoundNode == null || !notFoundNode.isArray()
                ? List.of()
                : readValue(notFoundNode, listType(String.class));
        return new CatalogQueryPort.LookupResult(products, notFound);
    }

    @Override
    public Map<String, PricingQueryPort.SkuPricing> resolvePricing(List<String> skuIds) {
        ResolvePricingRequest request = ResolvePricingRequest.newBuilder().addAllSkuIds(skuIds).build();
        ResolvePricingResponse response = call("ResolvePricing", () -> stub().resolvePricing(request));
        JsonNode pricing = jsonNode(response).get("pricing");
        if (pricing == null || pricing.isNull()) {
            return Map.of();
        }
        return readValue(pricing, mapType(PricingQueryPort.SkuPricing.class));
    }

    @Override
    public Optional<CartOperationsPort.CartSnapshot> findCart(String cartId) {
        FindCartRequest request = FindCartRequest.newBuilder().setCartId(cartId).build();
        return optionalCall("FindCart", () -> stub().findCart(request), CartOperationsPort.CartSnapshot.class, 404);
    }

    @Override
    public CartOperationsPort.CartSnapshot applyCartVoucher(String cartId, String userId, String voucherCode) {
        ApplyCartVoucherRequest request = ApplyCartVoucherRequest.newBuilder()
                .setCartId(cartId).setUserId(userId).setVoucherCode(voucherCode).build();
        CartSnapshot response = call("ApplyCartVoucher", () -> stub().applyCartVoucher(request));
        return toDto(response, CartOperationsPort.CartSnapshot.class);
    }

    @Override
    public CartOperationsPort.CartSnapshot applyCartVouchers(String cartId, String userId,
            List<String> voucherCodes) {
        ApplyCartVouchersRequest request = ApplyCartVouchersRequest.newBuilder()
                .setCartId(cartId).setUserId(userId).addAllVoucherCodes(voucherCodes).build();
        CartSnapshot response = call("ApplyCartVouchers", () -> stub().applyCartVouchers(request));
        return toDto(response, CartOperationsPort.CartSnapshot.class);
    }

    @Override
    public CartOperationsPort.CartSnapshot saveCart(String cartId, String userId, Map<String, Integer> items) {
        SaveCartRequest request = SaveCartRequest.newBuilder()
                .setCartId(cartId).setUserId(userId).putAllItems(items == null ? Map.of() : items).build();
        CartSnapshot response = call("SaveCart", () -> stub().saveCart(request));
        return toDto(response, CartOperationsPort.CartSnapshot.class);
    }

    @Override
    public CartOperationsPort.CartSnapshot clearCart(String cartId, String userId) {
        ClearCartRequest request = ClearCartRequest.newBuilder().setCartId(cartId).setUserId(userId).build();
        CartSnapshot response = call("ClearCart", () -> stub().clearCart(request));
        return toDto(response, CartOperationsPort.CartSnapshot.class);
    }

    @Override
    public CheckoutQuotePort.Quote quote(CheckoutQuotePort.QuoteRequest request) {
        CheckoutQuoteRequest protoRequest = parse(request, CheckoutQuoteRequest.newBuilder());
        CheckoutQuote response = call("QuoteCheckout", () -> stub().quoteCheckout(protoRequest));
        return toDto(response, CheckoutQuotePort.Quote.class);
    }

    @Override
    public OrderPlacementPort.PlacedOrder place(OrderPlacementPort.PlaceCommand command) {
        PlaceOrderRequest protoRequest = parse(command, PlaceOrderRequest.newBuilder());
        PlacedOrder response = call("PlaceOrder", () -> stub().placeOrder(protoRequest));
        return toDto(response, OrderPlacementPort.PlacedOrder.class);
    }

    @Override
    public PaymentInitiationPort.Result initiateSavedCardPayment(String orderId, String userId,
            String paymentMethodId, String returnUrl, String idempotencyKey) {
        InitiateSavedPaymentRequest.Builder builder = InitiateSavedPaymentRequest.newBuilder()
                .setOrderId(orderId).setUserId(userId).setPaymentMethodId(paymentMethodId)
                .setGateway("STRIPE").setIdempotencyKey(idempotencyKey);
        if (returnUrl != null) {
            builder.setReturnUrl(returnUrl);
        }
        PaymentResult response = call("InitiateSavedPayment", () -> stub().initiateSavedPayment(builder.build()));
        return toDto(response, PaymentInitiationPort.Result.class);
    }

    @Override
    public List<SavedPaymentMethodQueryPort.SavedPaymentMethod> listPaymentMethods(String userId) {
        ListSavedPaymentMethodsRequest request = ListSavedPaymentMethodsRequest.newBuilder()
                .setUserId(userId).build();
        ListSavedPaymentMethodsResponse response = call("ListSavedPaymentMethods",
                () -> stub().listSavedPaymentMethods(request));
        return extractList(response, "paymentMethods", SavedPaymentMethodQueryPort.SavedPaymentMethod.class);
    }

    @Override
    public VoucherWalletQueryPort.VoucherPage listVouchers(String userId, List<String> statuses, int page,
            int limit) {
        ListUserVouchersRequest.Builder builder = ListUserVouchersRequest.newBuilder()
                .setUserId(userId).setPage(page).setLimit(limit);
        if (statuses != null) {
            builder.addAllStatuses(statuses);
        }
        VoucherPage response = call("ListUserVouchers", () -> stub().listUserVouchers(builder.build()));
        return toDto(response, VoucherWalletQueryPort.VoucherPage.class);
    }

    @Override
    public PaymentInitiationPort.Result initiateVnpayPayment(String orderId, String userId, String returnUrl,
            String idempotencyKey) {
        InitiateRedirectPaymentRequest.Builder builder = InitiateRedirectPaymentRequest.newBuilder()
                .setOrderId(orderId).setUserId(userId).setGateway("VNPAY")
                .setIdempotencyKey(idempotencyKey);
        if (returnUrl != null) {
            builder.setReturnUrl(returnUrl);
        }
        InitiateRedirectPaymentRequest request = builder.build();
        try {
            PaymentResult response = call("InitiateRedirectPayment", () -> stub().initiateRedirectPayment(request));
            return toDto(response, PaymentInitiationPort.Result.class);
        } catch (RestClientResponseException ex) {
            int status = ex.getStatusCode().value();
            if (status >= 400 && status < 500 && status != 408 && status != 429) {
                return new PaymentInitiationPort.Result(
                        null, "FAILED", false, null, null, "VNPAY_INITIATION_REJECTED",
                        "VNPay payment could not be initiated");
            }
            throw ex;
        }
    }

    @Override
    public PaymentInitiationPort.Result syncPayment(String paymentId, String userId) {
        SyncPaymentRequest request = SyncPaymentRequest.newBuilder()
                .setPaymentId(paymentId).setUserId(userId).build();
        PaymentResult response = call("SyncPayment", () -> stub().syncPayment(request));
        return toDto(response, PaymentInitiationPort.Result.class);
    }

    @Override
    public void cancelPendingForOrder(String orderId, String reasonCode, String reason) {
        CancelPendingPaymentsRequest request = CancelPendingPaymentsRequest.newBuilder()
                .setOrderId(orderId).setReasonCode(reasonCode).setReason(reason).build();
        call("CancelPendingPayments", () -> stub().cancelPendingPayments(request));
    }

    @Override
    public Optional<OrderSnapshotQueryPort.OrderSnapshot> findOrder(String orderId) {
        FindOrderRequest request = FindOrderRequest.newBuilder().setOrderId(orderId).build();
        return optionalCall("FindOrder", () -> stub().findOrder(request),
                OrderSnapshotQueryPort.OrderSnapshot.class, 404);
    }

    @Override
    public Optional<AddressLookupPort.ResolvedAddress> resolveAddress(String countryCode, String province,
            String locality) {
        ResolveAddressRequest request = ResolveAddressRequest.newBuilder()
                .setCountryCode(countryCode).setProvince(province).setLocality(locality).build();
        return optionalCall("ResolveAddress", () -> stub().resolveAddress(request),
                AddressLookupPort.ResolvedAddress.class, 404);
    }

    @Override
    public Optional<AgentCredentialPort.AgentCredential> authenticateAgent(String apiKey) {
        AuthenticateAgentRequest request = AuthenticateAgentRequest.newBuilder().setApiKey(apiKey).build();
        return optionalCall("AuthenticateAgent", () -> stub().authenticateAgent(request),
                AgentCredentialPort.AgentCredential.class, 401);
    }

    @Override
    public boolean hasRole(String userId, String role) {
        HasRoleRequest request = HasRoleRequest.newBuilder().setUserId(userId).setRole(role).build();
        HasRoleResponse response = call("HasRole", () -> stub().hasRole(request));
        return response.getAllowed();
    }

    @Override
    public Optional<AionnCommerceClient.AuthUser> authenticateBuyer(String authorization) {
        AuthenticateBuyerRequest request = AuthenticateBuyerRequest.newBuilder()
                .setAuthorization(authorization == null ? "" : authorization).build();
        try {
            AuthenticatedUser response = call("AuthenticateBuyer", () -> stub().authenticateBuyer(request));
            return Optional.of(new AionnCommerceClient.AuthUser(response.getUserId(), response.getRolesList()));
        } catch (RestClientResponseException ex) {
            int status = ex.getStatusCode().value();
            if (status == 401 || status == 403) {
                return Optional.empty();
            }
            throw ex;
        }
    }

    @Override
    public void close() {
        channel.shutdown();
        try {
            if (!channel.awaitTermination(5, TimeUnit.SECONDS)) {
                channel.shutdownNow();
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            channel.shutdownNow();
        }
    }

    private UcpCommerceServiceGrpc.UcpCommerceServiceBlockingStub stub() {
        Metadata headers = new Metadata();
        headers.put(INTERNAL_TOKEN, properties.getInternalToken());
        return stub.withInterceptors(
                        MetadataUtils.newAttachHeadersInterceptor(headers),
                        new GrpcTracingClientInterceptor(openTelemetry))
                .withDeadlineAfter(properties.getGrpcDeadlineMs(), TimeUnit.MILLISECONDS);
    }

    private <T> T call(String method, Supplier<T> action) {
        try {
            return action.get();
        } catch (StatusRuntimeException ex) {
            throw translate(ex, method);
        }
    }

    private <T extends Message, D> Optional<D> optionalCall(String method, Supplier<T> action, Class<D> dtoType,
            int... emptyStatuses) {
        try {
            return Optional.ofNullable(toDto(call(method, action), dtoType));
        } catch (RestClientResponseException ex) {
            int status = ex.getStatusCode().value();
            for (int expected : emptyStatuses) {
                if (status == expected) {
                    return Optional.empty();
                }
            }
            throw ex;
        }
    }

    private <T extends Message> T parse(Object dto, Message.Builder builder) {
        try {
            protoParser.merge(objectMapper.writeValueAsString(dto), builder);
            @SuppressWarnings("unchecked")
            T message = (T) builder.build();
            return message;
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to map commerce gRPC request", ex);
        }
    }

    private <T> T toDto(MessageOrBuilder proto, Class<T> type) {
        try {
            return objectMapper.readValue(protoPrinter.print(proto), type);
        } catch (IOException ex) {
            throw new IllegalStateException("Invalid gRPC response payload", ex);
        }
    }

    private <T> List<T> extractList(MessageOrBuilder proto, String field, Class<T> type) {
        JsonNode node = jsonNode(proto).get(field);
        if (node == null || node.isNull()) {
            return List.of();
        }
        return readValue(node, listType(type));
    }

    private JsonNode jsonNode(MessageOrBuilder proto) {
        try {
            return objectMapper.readTree(protoPrinter.print(proto));
        } catch (IOException ex) {
            throw new IllegalStateException("Invalid gRPC response payload", ex);
        }
    }

    private <T> T readValue(JsonNode node, JavaType type) {
        try {
            return objectMapper.readValue(node.toString(), type);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Invalid gRPC response payload", ex);
        }
    }

    private RuntimeException translate(StatusRuntimeException ex, String method) {
        Metadata trailers = ex.getTrailers();
        String statusHeader = trailers == null ? null : trailers.get(HTTP_STATUS);
        if (statusHeader != null && !statusHeader.isBlank()) {
            try {
                int status = Integer.parseInt(statusHeader);
                if (status < 100 || status > 999) {
                    throw new NumberFormatException("HTTP status out of range");
                }
                String description = ex.getStatus().getDescription() == null ? "" : ex.getStatus().getDescription();
                return new RestClientResponseException(
                        "gRPC commerce call failed for " + method,
                        status,
                        "HTTP " + status,
                        HttpHeaders.EMPTY,
                        description.getBytes(StandardCharsets.UTF_8),
                        StandardCharsets.UTF_8);
            } catch (NumberFormatException ignored) {
            }
        }
        log.warn("gRPC commerce call {} failed: {}", method, ex.getStatus());
        return new ResourceAccessException("Commerce gRPC backend unavailable for " + method,
                new java.io.IOException("gRPC status " + ex.getStatus(), ex));
    }

    private JavaType listType(Class<?> element) {
        return objectMapper.getTypeFactory().constructCollectionType(List.class, element);
    }

    private JavaType mapType(Class<?> value) {
        return objectMapper.getTypeFactory().constructMapType(Map.class, String.class, value);
    }
}
