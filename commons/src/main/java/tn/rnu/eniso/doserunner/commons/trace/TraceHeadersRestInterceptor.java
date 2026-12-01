package tn.rnu.eniso.doserunner.commons.trace;

import org.springframework.http.HttpRequest;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;

import java.io.IOException;

/**
 * Copies the current {@link TraceContext} onto an outgoing HTTP call, without overwriting a header the caller set.
 * <pre>{@code RestClient.builder().requestInterceptor(new TraceHeadersRestInterceptor()).build()}</pre>
 */
public class TraceHeadersRestInterceptor implements ClientHttpRequestInterceptor {

    @Override
    public ClientHttpResponse intercept(HttpRequest request, byte[] body, ClientHttpRequestExecution execution)
            throws IOException {
        TraceContext.outgoingHeaders().forEach((name, value) -> {
            if (!request.getHeaders().containsHeader(name)) {
                request.getHeaders().set(name, value);
            }
        });
        return execution.execute(request, body);
    }
}
