package com.growloop.platform.web;

import java.net.http.HttpClient;
import java.time.Duration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/** Outbound HTTP with mandatory timeouts (03 §8, ADR-008: connect 1 s, read 3 s by default) and correlation ids. */
public final class HttpClients {

    private HttpClients() {
    }

    public static RestClient restClient(RestClient.Builder builder, Duration connectTimeout, Duration readTimeout) {
        HttpClient http = HttpClient.newBuilder().connectTimeout(connectTimeout).build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(readTimeout);
        return builder.requestFactory(factory)
                .requestInterceptor((request, body, execution) -> {
                    CorrelationId.current().ifPresent(id -> request.getHeaders().set(CorrelationId.HEADER, id));
                    return execution.execute(request, body);
                })
                .build();
    }
}
