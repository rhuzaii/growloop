package com.growloop.customer.config;

import com.growloop.platform.security.GrowLoopJwtAuthenticationConverter;
import com.growloop.platform.security.GrowLoopJwtValidators;
import com.growloop.platform.security.ProblemDetailsSecurityHandler;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.web.SecurityFilterChain;

/**
 * Customer self-service (ROLE_CUSTOMER) and, from Phase 3, business-user search (OWNER, MANAGER, STAFF; the business
 * comes from the token and the STAFF limits are applied in CustomerDirectoryService).
 */
@Configuration(proxyBeanMethods = false)
public class SecurityConfig {

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, JwtDecoder decoder) throws Exception {
        ProblemDetailsSecurityHandler problems = new ProblemDetailsSecurityHandler();
        http.authorizeHttpRequests(auth -> auth
                        .requestMatchers("/actuator/health", "/actuator/health/**", "/actuator/info").permitAll()
                        .requestMatchers("/api/v1/customers/register", "/api/v1/customers/me", "/api/v1/customers/me/preferences",
                                "/api/v1/customers/me/erasure-requests", "/api/v1/customers/me/erasure-requests/*")
                        .hasAuthority("ROLE_CUSTOMER")
                        .requestMatchers(org.springframework.http.HttpMethod.GET, "/api/v1/customers/summary").hasAnyAuthority("ROLE_OWNER", "ROLE_MANAGER")
                        .requestMatchers(org.springframework.http.HttpMethod.GET, "/api/v1/customers", "/api/v1/customers/*")
                        .hasAnyAuthority("ROLE_OWNER", "ROLE_MANAGER", "ROLE_STAFF")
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
    JwtDecoder jwtDecoder(CustomerProperties properties) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(properties.jwksUri()).jwsAlgorithm(SignatureAlgorithm.RS256).build();
        decoder.setJwtValidator(GrowLoopJwtValidators.userTokens(properties.issuer()));
        return decoder;
    }
}
