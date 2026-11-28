package com.growloop.business.config;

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
 * Validates user tokens itself (ADR-005: Gateway validation is never enough). Business-scoped endpoints need a
 * business-scoped staff token; fine-grained role rules are enforced in the services (ADR-011 §3).
 */
@Configuration(proxyBeanMethods = false)
public class SecurityConfig {

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, JwtDecoder decoder) throws Exception {
        ProblemDetailsSecurityHandler problems = new ProblemDetailsSecurityHandler();
        http.authorizeHttpRequests(auth -> auth
                        .requestMatchers("/actuator/health", "/actuator/health/**", "/actuator/info").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/businesses/register").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/v1/businesses/registrations/*", "/api/v1/businesses/public/*").permitAll()
                        .requestMatchers("/api/v1/businesses/me", "/api/v1/businesses/me/**", "/api/v1/staff", "/api/v1/staff/**")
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
    JwtDecoder jwtDecoder(BusinessProperties properties) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(properties.jwksUri()).jwsAlgorithm(SignatureAlgorithm.RS256).build();
        decoder.setJwtValidator(GrowLoopJwtValidators.userTokens(properties.issuer()));
        return decoder;
    }
}
