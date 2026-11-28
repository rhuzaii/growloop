package com.growloop.gateway;

import java.util.List;
import java.util.Locale;
import org.springframework.core.Ordered;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

/**
 * Removes headers a client could use to impersonate internal context (contracts/gateway §3, ADR-005 §1):
 * X-Internal-*, X-User-*, Forwarded and X-Forwarded-*. Runs before routing and security.
 */
@Component
class InboundHeaderSanitizer implements WebFilter, Ordered {

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        List<String> spoofable = exchange.getRequest().getHeaders().headerNames().stream()
                .filter(InboundHeaderSanitizer::isSpoofable).toList();
        if (spoofable.isEmpty()) {
            return chain.filter(exchange);
        }
        ServerHttpRequest cleaned = exchange.getRequest().mutate().headers(h -> spoofable.forEach(h::remove)).build();
        return chain.filter(exchange.mutate().request(cleaned).build());
    }

    static boolean isSpoofable(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        return n.startsWith("x-internal-") || n.startsWith("x-user-") || n.equals("forwarded") || n.startsWith("x-forwarded-");
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 1;
    }
}
