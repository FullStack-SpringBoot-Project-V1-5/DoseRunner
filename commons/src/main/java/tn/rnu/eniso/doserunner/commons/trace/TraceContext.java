package tn.rnu.eniso.doserunner.commons.trace;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The trace headers of the request being handled, kept for the outgoing calls it makes.
 * <p>
 * In the mesh, Envoy creates the spans. Jaeger can only link "order → dispatch" to "gateway → order" if the app
 * copies the incoming {@code traceparent}/{@code tracestate} (and {@code x-request-id}) onto its outgoing calls
 * (Istio docs, "Trace context propagation"). {@link CorrelationIdFilter} (HTTP) and
 * {@link TraceHeadersGrpcServerInterceptor} (gRPC) fill it; {@link TraceHeadersRestInterceptor} (RestClient /
 * RestTemplate) and {@link TraceHeadersGrpcClientInterceptor} (gRPC stubs) copy it out.
 * Without a mesh (compose, tests) there is no {@code traceparent}: only {@code x-request-id} = our trace id is
 * forwarded, which the next service's {@link CorrelationIdFilter} picks up.
 */
public final class TraceContext {

    /** W3C tracestate: list-members of printable ASCII, at most 512 chars (we never parse it, only forward it). */
    private static final Pattern SAFE_TRACESTATE = Pattern.compile("^[\\x20-\\x7E]{1,512}$");
    private static final ThreadLocal<Map<String, String>> CURRENT = new ThreadLocal<>();

    private TraceContext() {
    }

    /**
     * Remembers the headers to forward for the current thread.
     *
     * @param traceId     the trace id resolved by {@link CorrelationIdFilter#resolveTraceId}
     * @param traceparent the incoming header, forwarded only if it is valid and carries {@code traceId}
     * @param tracestate  the incoming header, forwarded only together with a valid traceparent
     */
    public static void open(String traceId, String traceparent, String tracestate) {
        Map<String, String> headers = new LinkedHashMap<>();
        if (traceparent != null && traceId.equals(CorrelationIdFilter.traceIdOf(traceparent))) {
            headers.put(TraceHeaders.TRACEPARENT, traceparent.trim());
            if (tracestate != null && SAFE_TRACESTATE.matcher(tracestate).matches()) {
                headers.put(TraceHeaders.TRACESTATE, tracestate);
            }
        }
        headers.put(TraceHeaders.REQUEST_ID, traceId);
        CURRENT.set(Collections.unmodifiableMap(headers));
    }

    /** Headers to add to an outgoing call; empty outside a request. */
    public static Map<String, String> outgoingHeaders() {
        Map<String, String> headers = CURRENT.get();
        return headers == null ? Map.of() : headers;
    }

    public static void clear() {
        CURRENT.remove();
    }
}
