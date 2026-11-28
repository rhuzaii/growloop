package com.growloop.gateway;

import com.growloop.platform.web.CorrelationId;
import java.nio.charset.StandardCharsets;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/** Problem Details bodies for errors produced by the Gateway itself (contracts/gateway §5). */
final class GatewayProblems {

    private GatewayProblems() {
    }

    static Mono<Void> write(ServerWebExchange exchange, HttpStatus status, String code, String title, String detail,
            boolean retryable, Long retryAfterSeconds) {
        ServerHttpResponse response = exchange.getResponse();
        if (response.isCommitted()) {
            return Mono.empty();
        }
        String correlationId = exchange.getResponse().getHeaders().getFirst(CorrelationId.HEADER);
        if (correlationId == null) {
            correlationId = CorrelationId.resolve(exchange.getRequest().getHeaders().getFirst(CorrelationId.HEADER));
        }
        response.setStatusCode(status);
        response.getHeaders().setContentType(MediaType.APPLICATION_PROBLEM_JSON);
        if (retryAfterSeconds != null) {
            response.getHeaders().set("Retry-After", Long.toString(retryAfterSeconds));
        }
        String body = "{\"type\":\"https://growloop.example/problems/" + code.toLowerCase().replace('_', '-') + "\","
                + "\"title\":\"" + title + "\",\"status\":" + status.value() + ",\"detail\":\"" + detail + "\","
                + "\"instance\":\"" + escape(exchange.getRequest().getPath().value()) + "\",\"code\":\"" + code + "\","
                + "\"correlationId\":\"" + correlationId + "\",\"retryable\":" + retryable + "}";
        DataBuffer buffer = response.bufferFactory().wrap(body.getBytes(StandardCharsets.UTF_8));
        return response.writeWith(Mono.just(buffer));
    }

    private static String escape(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
