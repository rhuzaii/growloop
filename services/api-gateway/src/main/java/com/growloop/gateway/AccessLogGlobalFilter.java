package com.growloop.gateway;

import com.growloop.platform.web.CorrelationId;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.core.Ordered;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/** Access log per routed request: method, route id, status, duration, correlation id. Never tokens or cookies. */
@Component
class AccessLogGlobalFilter implements GlobalFilter, Ordered {

    private static final Logger log = LoggerFactory.getLogger("growloop.gateway.access");

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        long start = System.nanoTime();
        return chain.filter(exchange).doFinally(signal -> {
            Route route = exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR);
            var status = exchange.getResponse().getStatusCode();
            log.info("{} {} route={} status={} durationMs={} correlationId={}", exchange.getRequest().getMethod(),
                    exchange.getRequest().getPath().value(), route == null ? "-" : route.getId(),
                    status == null ? "-" : status.value(), (System.nanoTime() - start) / 1_000_000,
                    exchange.getResponse().getHeaders().getFirst(CorrelationId.HEADER));
        });
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }
}
