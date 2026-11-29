package com.growloop.gateway;

import com.growloop.platform.security.GrowLoopJwtAuthenticationConverter;
import com.growloop.platform.security.GrowLoopJwtValidators;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.NimbusReactiveJwtDecoder;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.ReactiveJwtAuthenticationConverterAdapter;
import org.springframework.security.web.server.SecurityWebFilterChain;
import org.springframework.security.web.server.header.ReferrerPolicyServerHttpHeadersWriter.ReferrerPolicy;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.reactive.UrlBasedCorsConfigurationSource;

/**
 * Edge security (contracts/gateway §2–4): RS256 user tokens validated against Identity's JWKS on bearer routes only;
 * public routes pass through; everything unrouted (including /internal/** and /.well-known/**) falls through to a 404.
 * The Gateway never authorizes roles or tenants — every service does (06 §4).
 */
@Configuration(proxyBeanMethods = false)
class GatewaySecurityConfig {

    static final String[] BEARER_ROUTES = {
            "/api/v1/businesses/**", "/api/v1/staff/**", "/api/v1/customers/**", "/api/v1/purchases/**",
            "/api/v1/loyalty/**", "/api/v1/rewards/**", "/api/v1/engagement/**"};

    @Bean
    SecurityWebFilterChain securityWebFilterChain(ServerHttpSecurity http, ReactiveJwtDecoder decoder,
            UrlBasedCorsConfigurationSource cors) {
        var entryPoint = (org.springframework.security.web.server.ServerAuthenticationEntryPoint) (exchange, ex) ->
                GatewayProblems.write(exchange, HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "Authentication required",
                        "A valid access token is required.", false, null);
        return http
                .cors(c -> c.configurationSource(cors))
                .csrf(ServerHttpSecurity.CsrfSpec::disable)
                .httpBasic(ServerHttpSecurity.HttpBasicSpec::disable)
                .formLogin(ServerHttpSecurity.FormLoginSpec::disable)
                .logout(ServerHttpSecurity.LogoutSpec::disable)
                .requestCache(ServerHttpSecurity.RequestCacheSpec::disable)
                .headers(h -> h.cache(ServerHttpSecurity.HeaderSpec.CacheSpec::disable)
                        .referrerPolicy(r -> r.policy(ReferrerPolicy.NO_REFERRER)))
                .authorizeExchange(ex -> ex
                        .pathMatchers(HttpMethod.OPTIONS).permitAll()
                        // Public registration/lookup routes must be matched before the bearer /businesses/** rule.
                        .pathMatchers(HttpMethod.POST, "/api/v1/businesses/register").permitAll()
                        .pathMatchers(HttpMethod.GET, "/api/v1/businesses/registrations/**", "/api/v1/businesses/public/**").permitAll()
                        .pathMatchers(HttpMethod.GET, "/api/v1/auth/me").authenticated()
                        .pathMatchers(HttpMethod.POST, "/api/v1/auth/session/active-business").authenticated()
                        .pathMatchers(BEARER_ROUTES).authenticated()
                        .anyExchange().permitAll())
                .oauth2ResourceServer(rs -> rs
                        .jwt(jwt -> jwt.jwtDecoder(decoder)
                                .jwtAuthenticationConverter(new ReactiveJwtAuthenticationConverterAdapter(new GrowLoopJwtAuthenticationConverter())))
                        .authenticationEntryPoint(entryPoint))
                .exceptionHandling(e -> e.authenticationEntryPoint(entryPoint))
                .build();
    }

    @Bean
    ReactiveJwtDecoder reactiveJwtDecoder(@Value("${growloop.gateway.jwks-uri}") String jwksUri,
            @Value("${growloop.gateway.issuer}") String issuer) {
        NimbusReactiveJwtDecoder decoder = NimbusReactiveJwtDecoder.withJwkSetUri(jwksUri)
                .jwsAlgorithm(SignatureAlgorithm.RS256).build();
        decoder.setJwtValidator(GrowLoopJwtValidators.userTokens(issuer));
        return decoder;
    }

    @Bean
    UrlBasedCorsConfigurationSource corsConfigurationSource(@Value("${growloop.gateway.cors-allowed-origins:}") String origins) {
        CorsConfiguration cors = new CorsConfiguration();
        List<String> allowed = Arrays.stream(origins.split(",")).map(String::trim).filter(o -> !o.isEmpty() && !o.equals("*")
                && !o.equals("null")).toList();
        cors.setAllowedOrigins(allowed);
        cors.setAllowCredentials(true);
        cors.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        cors.setAllowedHeaders(List.of("Authorization", "Content-Type", "Idempotency-Key", "If-Match", "X-Correlation-Id",
                "X-CSRF-Token", "X-GrowLoop-App"));
        cors.setExposedHeaders(List.of("X-Correlation-Id", "Retry-After", "Location", "ETag", "Idempotent-Replayed"));
        cors.setMaxAge(Duration.ofSeconds(600));
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", cors);
        return source;
    }
}
