package tn.rnu.eniso.doserunner.commons.trace;

import io.grpc.ForwardingServerCallListener;
import io.grpc.Metadata;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import org.slf4j.MDC;

/**
 * The gRPC twin of {@link CorrelationIdFilter}: resolves the trace id from the call's metadata
 * ({@code traceparent} → {@code x-request-id} → generated), puts it in the MDC and in {@link TraceContext} while the
 * service code runs, then cleans up. gRPC may run each callback on a different thread, so every callback is wrapped.
 * <pre>{@code ServerInterceptors.intercept(fleetService, new TraceHeadersGrpcServerInterceptor())}</pre>
 */
public class TraceHeadersGrpcServerInterceptor implements ServerInterceptor {

    static final Metadata.Key<String> TRACEPARENT =
            Metadata.Key.of(TraceHeaders.TRACEPARENT, Metadata.ASCII_STRING_MARSHALLER);
    static final Metadata.Key<String> TRACESTATE =
            Metadata.Key.of(TraceHeaders.TRACESTATE, Metadata.ASCII_STRING_MARSHALLER);
    static final Metadata.Key<String> REQUEST_ID =
            Metadata.Key.of(TraceHeaders.REQUEST_ID, Metadata.ASCII_STRING_MARSHALLER);

    @Override
    public <Q, R> ServerCall.Listener<Q> interceptCall(ServerCall<Q, R> call, Metadata headers,
                                                       ServerCallHandler<Q, R> next) {
        String traceparent = headers.get(TRACEPARENT);
        String tracestate = headers.get(TRACESTATE);
        String traceId = CorrelationIdFilter.resolveTraceId(traceparent, headers.get(REQUEST_ID));
        ServerCall.Listener<Q> delegate = inScope(traceId, traceparent, tracestate, () -> next.startCall(call, headers));
        return new ForwardingServerCallListener.SimpleForwardingServerCallListener<>(delegate) {
            @Override
            public void onMessage(Q message) {
                inScope(traceId, traceparent, tracestate, () -> { super.onMessage(message); return null; });
            }

            @Override
            public void onHalfClose() {
                inScope(traceId, traceparent, tracestate, () -> { super.onHalfClose(); return null; });
            }

            @Override
            public void onCancel() {
                inScope(traceId, traceparent, tracestate, () -> { super.onCancel(); return null; });
            }

            @Override
            public void onComplete() {
                inScope(traceId, traceparent, tracestate, () -> { super.onComplete(); return null; });
            }

            @Override
            public void onReady() {
                inScope(traceId, traceparent, tracestate, () -> { super.onReady(); return null; });
            }
        };
    }

    private static <T> T inScope(String traceId, String traceparent, String tracestate,
                                 java.util.function.Supplier<T> body) {
        MDC.put(TraceHeaders.MDC_TRACE_ID, traceId);
        TraceContext.open(traceId, traceparent, tracestate);
        try {
            return body.get();
        } finally {
            TraceContext.clear();
            MDC.remove(TraceHeaders.MDC_TRACE_ID);
        }
    }
}
