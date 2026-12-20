package tn.rnu.eniso.doserunner.dispatch.config;

import io.grpc.Server;
import io.grpc.ServerInterceptors;
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder;
import java.net.InetSocketAddress;
import java.io.IOException;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;
import tn.rnu.eniso.doserunner.commons.trace.TraceHeadersGrpcServerInterceptor;
import tn.rnu.eniso.doserunner.dispatch.pres.FleetGrpcService;

@Component
@ConditionalOnProperty(name = "dispatch.grpc.enabled", havingValue = "true", matchIfMissing = true)
public class FleetGrpcServer implements SmartLifecycle {
    private final Server server;
    private volatile boolean running;
    public FleetGrpcServer(FleetGrpcService service, @Value("${dispatch.grpc.address:127.0.0.1}") String address,
                           @Value("${dispatch.grpc.port:9090}") int port) {
        if (port < 0 || port > 65535) throw new IllegalArgumentException("Invalid gRPC port");
        server = NettyServerBuilder.forAddress(new InetSocketAddress(address, port))
                .addService(ServerInterceptors.intercept(service, new TraceHeadersGrpcServerInterceptor())).build();
    }
    @Override public void start() {
        try { server.start(); running = true; }
        catch (IOException e) { throw new IllegalStateException("Cannot start Fleet gRPC server", e); }
    }
    @Override public void stop() {
        server.shutdown();
        try {
            if (!server.awaitTermination(5, TimeUnit.SECONDS)) server.shutdownNow();
        } catch (InterruptedException e) { server.shutdownNow(); Thread.currentThread().interrupt(); }
        finally { running = false; }
    }
    @Override public boolean isRunning() { return running; }
    public int port() { return server.getPort(); }
}
