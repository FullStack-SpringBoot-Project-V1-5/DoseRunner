package tn.rnu.eniso.doserunner.commons.trace;

import io.grpc.CallOptions;
import io.grpc.ManagedChannel;
import io.grpc.Metadata;
import io.grpc.MethodDescriptor;
import io.grpc.Server;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.ServerInterceptors;
import io.grpc.ServerServiceDefinition;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import io.grpc.stub.ClientCalls;
import io.grpc.stub.ServerCalls;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.http.HttpMethod;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.mock.http.client.MockClientHttpResponse;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.http.HttpStatus;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/** Istio can only link spans if the app forwards the incoming trace headers: HTTP in → HTTP/gRPC out, gRPC in. */
class TraceContextPropagationTest {

    private static final String TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";
    private static final String TRACEPARENT = "00-" + TRACE_ID + "-00f067aa0ba902b7-01";

    @AfterEach
    void clean() {
        TraceContext.clear();
        MDC.clear();
    }

    @Test
    void filterKeepsTraceparentAndTracestateForOutgoingCallsAndClearsAfterwards() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/orders");
        req.addHeader(TraceHeaders.TRACEPARENT, TRACEPARENT);
        req.addHeader(TraceHeaders.TRACESTATE, "vendor=abc");
        AtomicReference<Map<String, String>> seen = new AtomicReference<>();

        new CorrelationIdFilter().doFilter(req, new MockHttpServletResponse(),
                new MockFilterChain(new jakarta.servlet.http.HttpServlet() {
                }, (rq, rs, ch) -> seen.set(TraceContext.outgoingHeaders())));

        assertThat(seen.get()).containsExactlyInAnyOrderEntriesOf(Map.of(
                TraceHeaders.TRACEPARENT, TRACEPARENT,
                TraceHeaders.TRACESTATE, "vendor=abc",
                TraceHeaders.REQUEST_ID, TRACE_ID));
        assertThat(TraceContext.outgoingHeaders()).isEmpty();
    }

    @Test
    void withoutMeshOnlyTheRequestIdIsForwarded() {
        TraceContext.open("req-42", "garbage", "vendor=abc");
        assertThat(TraceContext.outgoingHeaders()).containsExactly(Map.entry(TraceHeaders.REQUEST_ID, "req-42"));
    }

    @Test
    void restInterceptorAddsHeadersWithoutOverwritingTheCallersOwn() throws Exception {
        TraceContext.open(TRACE_ID, TRACEPARENT, null);
        MockClientHttpRequest request = new MockClientHttpRequest(HttpMethod.GET, URI.create("http://dispatch/fleet"));
        request.getHeaders().set(TraceHeaders.REQUEST_ID, "set-by-caller");

        new TraceHeadersRestInterceptor().intercept(request, new byte[0],
                (r, b) -> new MockClientHttpResponse(new byte[0], HttpStatus.OK));

        assertThat(request.getHeaders().getFirst(TraceHeaders.TRACEPARENT)).isEqualTo(TRACEPARENT);
        assertThat(request.getHeaders().getFirst(TraceHeaders.REQUEST_ID)).isEqualTo("set-by-caller");
    }

    @Test
    void grpcClientSendsTheHeadersAndServerPutsTheTraceIdInMdc() throws Exception {
        MethodDescriptor<String, String> echo = MethodDescriptor.<String, String>newBuilder()
                .setType(MethodDescriptor.MethodType.UNARY)
                .setFullMethodName("test.Echo/Echo")
                .setRequestMarshaller(StringMarshaller.INSTANCE)
                .setResponseMarshaller(StringMarshaller.INSTANCE)
                .build();
        AtomicReference<String> seenTraceparent = new AtomicReference<>();
        AtomicReference<String> seenMdc = new AtomicReference<>();
        AtomicReference<Map<String, String>> seenContext = new AtomicReference<>();
        ServerInterceptor capture = new ServerInterceptor() {
            @Override
            public <Q, R> ServerCall.Listener<Q> interceptCall(ServerCall<Q, R> call, Metadata headers,
                                                               ServerCallHandler<Q, R> next) {
                seenTraceparent.set(headers.get(TraceHeadersGrpcServerInterceptor.TRACEPARENT));
                return next.startCall(call, headers);
            }
        };
        ServerServiceDefinition service = ServerServiceDefinition.builder("test.Echo")
                .addMethod(echo, ServerCalls.asyncUnaryCall((msg, out) -> {
                    seenMdc.set(MDC.get(TraceHeaders.MDC_TRACE_ID));
                    seenContext.set(TraceContext.outgoingHeaders());
                    out.onNext(msg);
                    out.onCompleted();
                }))
                .build();
        // ServerInterceptors.intercept: the last interceptor runs first → capture sees the raw metadata
        String name = InProcessServerBuilder.generateName();
        Server server = InProcessServerBuilder.forName(name).directExecutor()
                .addService(ServerInterceptors.intercept(service, new TraceHeadersGrpcServerInterceptor(), capture))
                .build().start();
        ManagedChannel channel = InProcessChannelBuilder.forName(name).directExecutor()
                .intercept(new TraceHeadersGrpcClientInterceptor()).build();
        try {
            TraceContext.open(TRACE_ID, TRACEPARENT, null);   // as if inside an HTTP request of order-service
            String reply = ClientCalls.blockingUnaryCall(channel, echo, CallOptions.DEFAULT, "eta?");
            TraceContext.clear();

            assertThat(reply).isEqualTo("eta?");
            assertThat(seenTraceparent.get()).isEqualTo(TRACEPARENT);
            assertThat(seenMdc.get()).isEqualTo(TRACE_ID);
            assertThat(seenContext.get()).containsEntry(TraceHeaders.TRACEPARENT, TRACEPARENT);
            assertThat(MDC.get(TraceHeaders.MDC_TRACE_ID)).isNull();
        } finally {
            channel.shutdownNow();
            server.shutdownNow();
        }
    }

    private enum StringMarshaller implements MethodDescriptor.Marshaller<String> {
        INSTANCE;

        @Override
        public InputStream stream(String value) {
            return new ByteArrayInputStream(value.getBytes(StandardCharsets.UTF_8));
        }

        @Override
        public String parse(InputStream stream) {
            try {
                return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            } catch (java.io.IOException e) {
                throw new IllegalStateException(e);
            }
        }
    }
}
