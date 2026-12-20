package com.aionn.ucp.infrastructure.integration.aionn;

import com.aionn.ucp.commerce.v1.AuthenticateAgentRequest;
import com.aionn.ucp.commerce.v1.AuthenticateBuyerRequest;
import com.aionn.ucp.commerce.v1.AuthenticatedUser;
import com.aionn.ucp.commerce.v1.CatalogLookupResult;
import com.aionn.ucp.commerce.v1.FindCatalogRequest;
import com.aionn.ucp.commerce.v1.HasRoleRequest;
import com.aionn.ucp.commerce.v1.HasRoleResponse;
import com.aionn.ucp.commerce.v1.InitiateRedirectPaymentRequest;
import com.aionn.ucp.commerce.v1.LookupCatalogRequest;
import com.aionn.ucp.commerce.v1.PaymentResult;
import com.aionn.ucp.commerce.v1.UcpCommerceServiceGrpc;
import com.aionn.ucp.application.port.out.commerce.CatalogQueryPort;
import com.aionn.ucp.application.port.out.commerce.PaymentInitiationPort;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import io.grpc.Metadata;
import io.grpc.Server;
import io.grpc.ServerInterceptor;
import io.grpc.ServerInterceptors;
import io.grpc.Status;
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder;
import io.grpc.stub.StreamObserver;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.context.Scope;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.ResourceAccessException;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GrpcCommerceTransportTest {

    private static final Metadata.Key<String> INTERNAL_TOKEN =
            Metadata.Key.of("x-internal-token", Metadata.ASCII_STRING_MARSHALLER);
    private static final Metadata.Key<String> HTTP_STATUS =
            Metadata.Key.of("http-status", Metadata.ASCII_STRING_MARSHALLER);
    private static final Metadata.Key<String> TRACEPARENT =
            Metadata.Key.of("traceparent", Metadata.ASCII_STRING_MARSHALLER);

    private Server server;
    private ManagedChannel channel;

    @AfterEach
    void tearDown() {
        if (channel != null) {
            channel.shutdownNow();
        }
        if (server != null) {
            server.shutdownNow();
        }
    }

    @Test
    void sendsTypedRequestWithInternalTokenAndParsesResponse() throws Exception {
        FakeCommerceService fake = new FakeCommerceService();
        GrpcCommerceTransport transport = transport(fake);

        assertThat(transport.hasRole("user-1", "ADMIN")).isTrue();

        assertThat(fake.lastUserId.get()).isEqualTo("user-1");
        assertThat(fake.lastRole.get()).isEqualTo("ADMIN");
        assertThat(fake.lastHeaders.get().get(INTERNAL_TOKEN)).isEqualTo("secret-token");
    }

    @Test
    void mapsNotFoundToEmptyOptional() throws Exception {
        FakeCommerceService fake = new FakeCommerceService();
        GrpcCommerceTransport transport = transport(fake);

        assertThat(transport.findCatalog("missing")).isEmpty();
        assertThat(fake.lastId.get()).isEqualTo("missing");
    }

    @Test
    void sendsApiKeyAndMapsUnauthorizedToEmpty() throws Exception {
        FakeCommerceService fake = new FakeCommerceService();
        GrpcCommerceTransport transport = transport(fake);

        assertThat(transport.authenticateAgent("agent-key-1")).isEmpty();
        assertThat(fake.lastApiKey.get()).isEqualTo("agent-key-1");
    }

    @Test
    void sendsAuthorizationAndMapsBuyerLookup() throws Exception {
        FakeCommerceService fake = new FakeCommerceService();
        GrpcCommerceTransport transport = transport(fake);

        Optional<AionnCommerceClient.AuthUser> user = transport.authenticateBuyer("Bearer token-1");

        assertThat(user).isPresent();
        assertThat(user.get().userId()).isEqualTo("buyer-1");
        assertThat(user.get().roleSet()).containsExactly("BUYER");
        assertThat(fake.lastAuthorization.get()).isEqualTo("Bearer token-1");
    }

    @Test
    void lookupMapsOmittedProductsToEmptyListAndKeepsNotFound() throws Exception {
        FakeCommerceService fake = new FakeCommerceService();
        GrpcCommerceTransport transport = transport(fake);

        CatalogQueryPort.LookupResult result = transport.lookup(List.of("missing-1"));

        assertThat(result.products()).isEmpty();
        assertThat(result.notFound()).containsExactly("missing-1");
    }

    @Test
    void vnpayPaymentAllowsNullReturnUrl() throws Exception {
        FakeCommerceService fake = new FakeCommerceService();
        GrpcCommerceTransport transport = transport(fake);

        PaymentInitiationPort.Result result = transport.initiateVnpayPayment(
                "order-1", "user-1", null, "idem-1");

        assertThat(result.paymentId()).isEqualTo("pay-1");
        assertThat(fake.lastReturnUrl.get()).isNull();
    }

    @Test
    void outOfRangeHttpStatusTrailerBecomesResourceAccessException() throws Exception {
        FakeCommerceService fake = new FakeCommerceService();
        fake.invalidRoleStatus = true;
        GrpcCommerceTransport transport = transport(fake);

        assertThatThrownBy(() -> transport.hasRole("user-1", "ADMIN"))
                .isInstanceOf(ResourceAccessException.class);
    }

    @Test
    void unavailableServerBecomesResourceAccessException() {
        CommerceClientProperties properties = new CommerceClientProperties();
        properties.setInternalToken("secret-token");
        properties.setGrpcDeadlineMs(500);
        ManagedChannel unavailable = ManagedChannelBuilder.forTarget("127.0.0.1:1").usePlaintext().build();
        try (GrpcCommerceTransport transport = new GrpcCommerceTransport(
                unavailable,
                UcpCommerceServiceGrpc.newBlockingStub(unavailable),
                new ObjectMapper(),
                properties)) {
            assertThatThrownBy(() -> transport.hasRole("u", "ADMIN"))
                    .isInstanceOf(ResourceAccessException.class);
        }
    }

    @Test
    void injectsW3cTraceparentIntoGrpcMetadata() throws Exception {
        FakeCommerceService fake = new FakeCommerceService();
        OpenTelemetry openTelemetry = OpenTelemetrySdk.builder()
                .setTracerProvider(SdkTracerProvider.builder().build())
                .build();
        Span span = openTelemetry.getTracer("test").spanBuilder("ucp.request").startSpan();
        try (Scope ignored = span.makeCurrent()) {
            GrpcCommerceTransport transport = transport(fake, openTelemetry);

            assertThat(transport.hasRole("user-1", "ADMIN")).isTrue();

            assertThat(fake.lastHeaders.get().get(TRACEPARENT))
                    .startsWith("00-" + span.getSpanContext().getTraceId() + "-");
        } finally {
            span.end();
        }
    }

    private GrpcCommerceTransport transport(FakeCommerceService fake) throws Exception {
        return transport(fake, OpenTelemetry.noop());
    }

    private GrpcCommerceTransport transport(FakeCommerceService fake, OpenTelemetry openTelemetry) throws Exception {
        ServerInterceptor capture = new ServerInterceptor() {
            @Override
            public <ReqT, RespT> io.grpc.ServerCall.Listener<ReqT> interceptCall(
                    io.grpc.ServerCall<ReqT, RespT> call,
                    Metadata incoming,
                    io.grpc.ServerCallHandler<ReqT, RespT> next) {
                fake.lastHeaders.set(incoming);
                return next.startCall(call, incoming);
            }
        };
        server = NettyServerBuilder.forPort(0)
                .addService(ServerInterceptors.intercept(fake, capture))
                .build()
                .start();
        channel = ManagedChannelBuilder.forTarget("127.0.0.1:" + server.getPort()).usePlaintext().build();
        CommerceClientProperties properties = new CommerceClientProperties();
        properties.setInternalToken("secret-token");
        properties.setGrpcDeadlineMs(2000);
        return new GrpcCommerceTransport(
                channel,
                UcpCommerceServiceGrpc.newBlockingStub(channel),
                new ObjectMapper(),
                properties,
                openTelemetry);
    }

    private static final class FakeCommerceService extends UcpCommerceServiceGrpc.UcpCommerceServiceImplBase {

        private final AtomicReference<Metadata> lastHeaders = new AtomicReference<>();
        private final AtomicReference<String> lastUserId = new AtomicReference<>();
        private final AtomicReference<String> lastRole = new AtomicReference<>();
        private final AtomicReference<String> lastId = new AtomicReference<>();
        private final AtomicReference<String> lastApiKey = new AtomicReference<>();
        private final AtomicReference<String> lastAuthorization = new AtomicReference<>();
        private final AtomicReference<String> lastReturnUrl = new AtomicReference<>();
        private boolean invalidRoleStatus;

        @Override
        public void hasRole(HasRoleRequest request, StreamObserver<HasRoleResponse> responseObserver) {
            lastUserId.set(request.getUserId());
            lastRole.set(request.getRole());
            if (invalidRoleStatus) {
                Metadata trailers = new Metadata();
                trailers.put(HTTP_STATUS, "99");
                responseObserver.onError(Status.UNKNOWN.asRuntimeException(trailers));
                return;
            }
            responseObserver.onNext(HasRoleResponse.newBuilder().setAllowed(true).build());
            responseObserver.onCompleted();
        }

        @Override
        public void findCatalog(FindCatalogRequest request,
                StreamObserver<com.aionn.ucp.commerce.v1.CatalogProductView> responseObserver) {
            lastId.set(request.getId());
            Metadata trailers = new Metadata();
            trailers.put(HTTP_STATUS, "404");
            responseObserver.onError(Status.NOT_FOUND.asRuntimeException(trailers));
        }

        @Override
        public void authenticateAgent(AuthenticateAgentRequest request,
                StreamObserver<com.aionn.ucp.commerce.v1.AgentCredential> responseObserver) {
            lastApiKey.set(request.getApiKey());
            Metadata trailers = new Metadata();
            trailers.put(HTTP_STATUS, "401");
            responseObserver.onError(Status.UNAUTHENTICATED.asRuntimeException(trailers));
        }

        @Override
        public void authenticateBuyer(AuthenticateBuyerRequest request,
                StreamObserver<AuthenticatedUser> responseObserver) {
            lastAuthorization.set(request.getAuthorization());
            responseObserver.onNext(AuthenticatedUser.newBuilder()
                    .setUserId("buyer-1").addRoles("BUYER").build());
            responseObserver.onCompleted();
        }

        @Override
        public void lookupCatalog(LookupCatalogRequest request,
                StreamObserver<CatalogLookupResult> responseObserver) {
            responseObserver.onNext(CatalogLookupResult.newBuilder()
                    .addNotFound("missing-1").build());
            responseObserver.onCompleted();
        }

        @Override
        public void initiateRedirectPayment(InitiateRedirectPaymentRequest request,
                StreamObserver<PaymentResult> responseObserver) {
            String returnUrl = request.getReturnUrl();
            lastReturnUrl.set(returnUrl == null || returnUrl.isEmpty() ? null : returnUrl);
            responseObserver.onNext(PaymentResult.newBuilder()
                    .setPaymentId("pay-1").setStatus("PENDING").build());
            responseObserver.onCompleted();
        }
    }
}
