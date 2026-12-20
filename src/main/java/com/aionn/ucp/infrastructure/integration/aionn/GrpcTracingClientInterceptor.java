package com.aionn.ucp.infrastructure.integration.aionn;

import io.grpc.CallOptions;
import io.grpc.Channel;
import io.grpc.ClientCall;
import io.grpc.ClientInterceptor;
import io.grpc.ForwardingClientCall;
import io.grpc.ForwardingClientCallListener;
import io.grpc.Metadata;
import io.grpc.MethodDescriptor;
import io.grpc.Status;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import io.opentelemetry.context.propagation.TextMapSetter;

import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Creates a client span for each commerce gRPC call and injects its W3C
 * traceparent into the gRPC metadata so ordering-service can continue the trace.
 */
final class GrpcTracingClientInterceptor implements ClientInterceptor {

    private static final TextMapSetter<Metadata> METADATA_SETTER = (carrier, key, value) -> {
        if (carrier != null && key != null && value != null) {
            carrier.put(Metadata.Key.of(key.toLowerCase(Locale.ROOT), Metadata.ASCII_STRING_MARSHALLER), value);
        }
    };

    private final Tracer tracer;

    GrpcTracingClientInterceptor(OpenTelemetry openTelemetry) {
        OpenTelemetry otel = openTelemetry == null ? OpenTelemetry.noop() : openTelemetry;
        this.tracer = otel.getTracer("com.aionn.ucp.grpc");
    }

    @Override
    public <ReqT, RespT> ClientCall<ReqT, RespT> interceptCall(
            MethodDescriptor<ReqT, RespT> method,
            CallOptions callOptions,
            Channel next) {
        Span span = tracer.spanBuilder(method.getFullMethodName())
                .setSpanKind(SpanKind.CLIENT)
                .startSpan();
        return new ForwardingClientCall.SimpleForwardingClientCall<>(next.newCall(method, callOptions)) {
            private final AtomicBoolean ended = new AtomicBoolean();

            @Override
            public void start(Listener<RespT> responseListener, Metadata headers) {
                try (Scope ignored = span.makeCurrent()) {
                    W3CTraceContextPropagator.getInstance().inject(Context.current(), headers, METADATA_SETTER);
                    super.start(new ForwardingClientCallListener.SimpleForwardingClientCallListener<>(responseListener) {
                        @Override
                        public void onClose(Status status, Metadata trailers) {
                            finish(status);
                            super.onClose(status, trailers);
                        }
                    }, headers);
                } catch (RuntimeException ex) {
                    span.recordException(ex);
                    finish(Status.INTERNAL.withCause(ex));
                    throw ex;
                }
            }

            @Override
            public void cancel(String message, Throwable cause) {
                finish(Status.CANCELLED.withDescription(message).withCause(cause));
                super.cancel(message, cause);
            }

            private void finish(Status status) {
                if (!ended.compareAndSet(false, true)) {
                    return;
                }
                if (status.isOk()) {
                    span.setStatus(StatusCode.OK);
                } else {
                    span.setStatus(StatusCode.ERROR, status.getDescription() == null
                            ? status.getCode().name() : status.getDescription());
                    if (status.getCause() != null) {
                        span.recordException(status.getCause());
                    }
                }
                span.end();
            }
        };
    }
}
