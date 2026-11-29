package com.growloop.engagement.config;

import com.growloop.platform.security.GrowLoopJwtAuthenticationConverter;
import com.growloop.platform.security.GrowLoopJwtValidators;
import com.growloop.platform.security.ProblemDetailsSecurityHandler;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.web.SecurityFilterChain;

/**
 * Role rules of contracts/engagement/openapi.yaml (ADR-011 §3, ADR-015 G15). Enforced here and again in the services;
 * the business is always the token's business_id and a customer always the token's sub.
 */
@Configuration(proxyBeanMethods = false)
public class SecurityConfig {

    private static final String[] MANAGERS = {"ROLE_OWNER", "ROLE_MANAGER"};
    private static final String[] BUSINESS_USERS = {"ROLE_OWNER", "ROLE_MANAGER", "ROLE_STAFF"};

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, JwtDecoder decoder) throws Exception {
        ProblemDetailsSecurityHandler problems = new ProblemDetailsSecurityHandler();
        http.authorizeHttpRequests(auth -> auth
                        .requestMatchers("/actuator/health", "/actuator/health/**", "/actuator/info").permitAll()
                        // Metrics stay on the service port; the Gateway never routes /actuator/**.
                        .requestMatchers(HttpMethod.GET, "/actuator/metrics", "/actuator/metrics/**").permitAll()
                        .requestMatchers("/api/v1/engagement/me", "/api/v1/engagement/me/**").hasAuthority("ROLE_CUSTOMER")
                        .requestMatchers(HttpMethod.GET, "/api/v1/engagement/settings").hasAnyAuthority(BUSINESS_USERS)
                        .requestMatchers(HttpMethod.GET, "/api/v1/engagement/missions/*/participants", "/api/v1/engagement/challenges/*/participants",
                                "/api/v1/engagement/badges/*/unlocks", "/api/v1/engagement/streaks", "/api/v1/engagement/summary")
                        .hasAnyAuthority(MANAGERS)
                        .requestMatchers(HttpMethod.GET, "/api/v1/engagement/missions", "/api/v1/engagement/missions/*",
                                "/api/v1/engagement/challenges", "/api/v1/engagement/challenges/*", "/api/v1/engagement/badges",
                                "/api/v1/engagement/badges/*").hasAnyAuthority(BUSINESS_USERS)
                        .requestMatchers(HttpMethod.PUT, "/api/v1/engagement/settings", "/api/v1/engagement/missions/*",
                                "/api/v1/engagement/challenges/*", "/api/v1/engagement/badges/*").hasAnyAuthority(MANAGERS)
                        .requestMatchers(HttpMethod.POST, "/api/v1/engagement/missions", "/api/v1/engagement/missions/*/*",
                                "/api/v1/engagement/challenges", "/api/v1/engagement/challenges/*/*", "/api/v1/engagement/badges",
                                "/api/v1/engagement/badges/*/*").hasAnyAuthority(MANAGERS)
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
    JwtDecoder jwtDecoder(EngagementProperties properties) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(properties.jwksUri()).jwsAlgorithm(SignatureAlgorithm.RS256).build();
        decoder.setJwtValidator(GrowLoopJwtValidators.userTokens(properties.issuer()));
        return decoder;
    }
}
