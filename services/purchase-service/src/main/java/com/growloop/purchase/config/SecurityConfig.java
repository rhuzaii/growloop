package com.growloop.purchase.config;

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
 * Role rules of contracts/purchase/openapi.yaml (ADR-011 §3), enforced here AND re-checked in the service layer.
 * Business scope is never taken from the request: it is the token's business_id claim (checked in PurchaseService).
 */
@Configuration(proxyBeanMethods = false)
public class SecurityConfig {

    private static final String[] BUSINESS_USERS = {"ROLE_OWNER", "ROLE_MANAGER", "ROLE_STAFF"};

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, JwtDecoder decoder) throws Exception {
        ProblemDetailsSecurityHandler problems = new ProblemDetailsSecurityHandler();
        http.authorizeHttpRequests(auth -> auth
                        .requestMatchers("/actuator/health", "/actuator/health/**", "/actuator/info").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/v1/customers/me/purchases").hasAuthority("ROLE_CUSTOMER")
                        .requestMatchers(HttpMethod.POST, "/api/v1/purchases").hasAnyAuthority(BUSINESS_USERS)
                        .requestMatchers(HttpMethod.GET, "/api/v1/purchases").hasAnyAuthority(BUSINESS_USERS)
                        .requestMatchers(HttpMethod.POST, "/api/v1/purchases/*/cancel").hasAnyAuthority("ROLE_OWNER", "ROLE_MANAGER")
                        .requestMatchers(HttpMethod.GET, "/api/v1/purchases/summary").hasAnyAuthority(BUSINESS_USERS)
                        .requestMatchers(HttpMethod.GET, "/api/v1/purchases/*").hasAnyAuthority("ROLE_OWNER", "ROLE_MANAGER", "ROLE_STAFF", "ROLE_CUSTOMER")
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
    JwtDecoder jwtDecoder(PurchaseProperties properties) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(properties.jwksUri()).jwsAlgorithm(SignatureAlgorithm.RS256).build();
        decoder.setJwtValidator(GrowLoopJwtValidators.userTokens(properties.issuer()));
        return decoder;
    }
}
