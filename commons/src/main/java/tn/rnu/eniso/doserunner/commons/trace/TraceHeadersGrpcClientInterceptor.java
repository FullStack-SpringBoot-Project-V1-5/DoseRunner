package tn.rnu.eniso.doserunner.commons.trace;

import io.grpc.CallOptions;
import io.grpc.Channel;
import io.grpc.ClientCall;
import io.grpc.ClientInterceptor;
import io.grpc.ForwardingClientCall;
import io.grpc.Metadata;
import io.grpc.MethodDescriptor;

import java.util.Map;

/**
 * Copies the current {@link TraceContext} into the metadata (HTTP/2 headers) of an outgoing gRPC call, so Envoy
 * links the order → dispatch {@code FleetService} span to the incoming request.
 * <pre>{@code FleetServiceGrpc.newBlockingStub(channel).withInterceptors(new TraceHeadersGrpcClientInterceptor())}</pre>
 * Needs {@code io.grpc:grpc-api} on the classpath (optional in commons; contracts brings it).
 */
public class TraceHeadersGrpcClientInterceptor implements ClientInterceptor {

    @Override
    public <Q, R> ClientCall<Q, R> interceptCall(MethodDescriptor<Q, R> method, CallOptions options, Channel next) {
        // read on the calling thread: the request thread that holds the TraceContext
        Map<String, String> headers = TraceContext.outgoingHeaders();
        return new ForwardingClientCall.SimpleForwardingClientCall<>(next.newCall(method, options)) {
            @Override
            public void start(Listener<R> listener, Metadata metadata) {
                headers.forEach((name, value) -> {
                    Metadata.Key<String> key = Metadata.Key.of(name, Metadata.ASCII_STRING_MARSHALLER);
                    if (!metadata.containsKey(key)) {
                        metadata.put(key, value);
                    }
                });
                super.start(listener, metadata);
            }
        };
    }
}
