package com.growloop.gateway;

import java.time.Duration;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.filter.GatewayFilter;
import org.springframework.cloud.gateway.filter.factory.AbstractGatewayFilterFactory;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

/**
 * Fixed-window rate limit backed by Redis (ADR-005 §7). Usage in a route: {@code RateLimit=ip,10,60} (key, limit,
 * window seconds). {@code ip} keys by client address; {@code sub} by the authenticated subject. Exceeding the limit
 * returns 429 RATE_LIMITED with Retry-After. If Redis is unreachable the request is allowed (fail-open) and a warning
 * is logged: Identity's own lockout and OTP limits still apply.
 */
@Component
class RateLimitGatewayFilterFactory extends AbstractGatewayFilterFactory<RateLimitGatewayFilterFactory.Config> {

    private static final Logger log = LoggerFactory.getLogger(RateLimitGatewayFilterFactory.class);
    private final ReactiveStringRedisTemplate redis;

    RateLimitGatewayFilterFactory(ReactiveStringRedisTemplate redis) {
        super(Config.class);
        this.redis = redis;
    }

    public static class Config {
        private String key = "ip";
        private int limit;
        private int windowSeconds;

        public String getKey() { return key; }
        public void setKey(String key) { this.key = key; }
        public int getLimit() { return limit; }
        public void setLimit(int limit) { this.limit = limit; }
        public int getWindowSeconds() { return windowSeconds; }
        public void setWindowSeconds(int windowSeconds) { this.windowSeconds = windowSeconds; }
    }

    @Override
    public List<String> shortcutFieldOrder() {
        return List.of("key", "limit", "windowSeconds");
    }

    @Override
    public GatewayFilter apply(Config config) {
        Duration window = Duration.ofSeconds(config.getWindowSeconds());
        return (exchange, chain) -> {
            Route route = exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR);
            String routeId = route == null ? "unknown" : route.getId();
            return resolveKey(config.getKey(), exchange).flatMap(subject -> {
                String redisKey = "gateway:rl:" + routeId + ":" + subject;
                return redis.opsForValue().increment(redisKey)
                        .flatMap(count -> (count == 1 ? redis.expire(redisKey, window) : Mono.just(true)).thenReturn(count))
                        .flatMap(count -> {
                            if (count <= config.getLimit()) {
                                return chain.filter(exchange);
                            }
                            return redis.getExpire(redisKey).defaultIfEmpty(window).flatMap(ttl -> GatewayProblems.write(exchange,
                                    HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMITED", "Too many requests",
                                    "Rate limit exceeded. Retry later.", true, Math.max(1, ttl.toSeconds())));
                        })
                        .onErrorResume(e -> !(e instanceof org.springframework.web.server.ResponseStatusException)
                                && isRedisFailure(e), e -> {
                            log.warn("Rate limiter unavailable for route {}; allowing request: {}", routeId, e.toString());
                            return chain.filter(exchange);
                        });
            });
        };
    }

    private static boolean isRedisFailure(Throwable e) {
        return e.getClass().getName().startsWith("org.springframework.data.redis")
                || e.getClass().getName().startsWith("io.lettuce")
                || e instanceof org.springframework.dao.DataAccessException;
    }

    private static Mono<String> resolveKey(String key, org.springframework.web.server.ServerWebExchange exchange) {
        if ("sub".equals(key)) {
            return ReactiveSecurityContextHolder.getContext()
                    .map(ctx -> "sub:" + ctx.getAuthentication().getName())
                    .defaultIfEmpty("anonymous");
        }
        var address = exchange.getRequest().getRemoteAddress();
        return Mono.just("ip:" + (address == null || address.getAddress() == null ? "unknown" : address.getAddress().getHostAddress()));
    }
}
