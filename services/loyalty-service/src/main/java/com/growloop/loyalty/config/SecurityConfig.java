package com.growloop.loyalty.config;

import com.growloop.platform.security.GrowLoopJwtAuthenticationConverter;
import com.growloop.platform.security.GrowLoopJwtValidators;
import com.growloop.platform.security.ProblemDetailsSecurityHandler;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.web.SecurityFilterChain;

/**
 * Role rules of contracts/loyalty/openapi.yaml (ADR-011 §3). Enforced here and again in the services; the business is
 * always the token's business_id and a customer always the token's sub.
 */
@Configuration(proxyBeanMethods = false)
public class SecurityConfig {

    private static final String[] MANAGERS = {"ROLE_OWNER", "ROLE_MANAGER"};
    private static final String[] BUSINESS_USERS = {"ROLE_OWNER", "ROLE_MANAGER", "ROLE_STAFF"};

    public static final String SERVICE_ID = "loyalty-service";

    /** {@code /internal/**}: service tokens only (aud loyalty-service, principal_type SERVICE) with scope checks (ADR-005 §8). */
    @Bean
    @Order(1)
    SecurityFilterChain internalChain(HttpSecurity http, LoyaltyProperties properties) throws Exception {
        ProblemDetailsSecurityHandler problems = new ProblemDetailsSecurityHandler();
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(properties.jwksUri()).jwsAlgorithm(SignatureAlgorithm.RS256).build();
        decoder.setJwtValidator(GrowLoopJwtValidators.serviceTokens(properties.issuer(), SERVICE_ID));
        http.securityMatcher("/internal/**")
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/internal/v1/loyalty/holds", "/internal/v1/loyalty/holds/**").hasAuthority("SCOPE_loyalty.holds")
                        .requestMatchers(HttpMethod.GET, "/internal/v1/loyalty/programs/activated").hasAuthority("SCOPE_loyalty.programs.read")
                        .requestMatchers("/internal/v1/loyalty/bonuses", "/internal/v1/loyalty/bonuses/*").hasAuthority("SCOPE_loyalty.bonuses")
                        .anyRequest().denyAll())
                .oauth2ResourceServer(rs -> rs
                        .jwt(jwt -> jwt.decoder(decoder).jwtAuthenticationConverter(new GrowLoopJwtAuthenticationConverter()))
                        .authenticationEntryPoint(problems).accessDeniedHandler(problems))
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .exceptionHandling(ex -> ex.authenticationEntryPoint(problems).accessDeniedHandler(problems));
        return http.build();
    }

    @Bean
    @Order(2)
    SecurityFilterChain securityFilterChain(HttpSecurity http, JwtDecoder decoder) throws Exception {
        ProblemDetailsSecurityHandler problems = new ProblemDetailsSecurityHandler();
        http.authorizeHttpRequests(auth -> auth
                        .requestMatchers("/actuator/health", "/actuator/health/**", "/actuator/info").permitAll()
                        // Metrics stay on the service port; the Gateway never routes /actuator/** (L11).
                        .requestMatchers(HttpMethod.GET, "/actuator/metrics", "/actuator/metrics/**").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/v1/loyalty/programs/active")
                        .hasAnyAuthority("ROLE_OWNER", "ROLE_MANAGER", "ROLE_STAFF", "ROLE_CUSTOMER")
                        .requestMatchers(HttpMethod.GET, "/api/v1/loyalty/me", "/api/v1/loyalty/me/transactions").hasAuthority("ROLE_CUSTOMER")
                        .requestMatchers(HttpMethod.GET, "/api/v1/loyalty/accounts/*/transactions").hasAnyAuthority(MANAGERS)
                        .requestMatchers(HttpMethod.GET, "/api/v1/loyalty/accounts/*").hasAnyAuthority(BUSINESS_USERS)
                        .requestMatchers(HttpMethod.GET, "/api/v1/loyalty/accounts", "/api/v1/loyalty/ledger", "/api/v1/loyalty/summary")
                        .hasAnyAuthority(MANAGERS)
                        .requestMatchers(HttpMethod.POST, "/api/v1/loyalty/adjustments").hasAnyAuthority(MANAGERS)
                        .requestMatchers("/api/v1/loyalty/programs", "/api/v1/loyalty/programs/**").hasAnyAuthority(MANAGERS)
                        .anyRequest().denyAll())
                .oauth2ResourceServer(rs -> rs
                        .jwt(jwt -> jwt.decoder(decoder).jwtAuthenticationConverter(new GrowLoopJwtAuthenticationConverter()))
                        .authenticationEntryPoint(problems).accessDeniedHandler(problems))
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .exceptionHandling(ex -> ex.authenticationEntryPoint(problems).accessDeniedHandler(problems));
        return http.build();
    }

    @Bean
    JwtDecoder jwtDecoder(LoyaltyProperties properties) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(properties.jwksUri()).jwsAlgorithm(SignatureAlgorithm.RS256).build();
        decoder.setJwtValidator(GrowLoopJwtValidators.userTokens(properties.issuer()));
        return decoder;
    }
}
