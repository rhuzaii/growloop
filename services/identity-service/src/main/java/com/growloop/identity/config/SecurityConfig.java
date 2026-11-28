package com.growloop.identity.config;

import com.growloop.platform.security.GrowLoopJwtAuthenticationConverter;
import com.growloop.platform.security.GrowLoopJwtValidators;
import com.growloop.platform.security.ProblemDetailsSecurityHandler;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.jwk.RSAKey;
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
 * Two filter chains (ADR-005):
 * 1. {@code /internal/**}: service tokens only (aud=identity-service, principal_type=SERVICE) with scope checks;
 *    the client-credentials token endpoint authenticates clients itself.
 * 2. Everything else: public auth endpoints, user-token endpoints ({@code /me}, active-business), deny-all otherwise.
 * Cookie-authenticated endpoints (refresh/logout) are protected by Origin + synchronizer-token checks in code.
 */
@Configuration(proxyBeanMethods = false)
public class SecurityConfig {

    public static final String SERVICE_ID = "identity-service";

    @Bean
    @Order(1)
    SecurityFilterChain internalChain(HttpSecurity http, RSAKey signingKey, IdentityProperties properties) throws Exception {
        ProblemDetailsSecurityHandler problems = new ProblemDetailsSecurityHandler();
        NimbusJwtDecoder decoder = decoder(signingKey);
        decoder.setJwtValidator(GrowLoopJwtValidators.serviceTokens(properties.issuer(), SERVICE_ID));
        http.securityMatcher("/internal/**")
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.POST, "/internal/v1/oauth/token").permitAll()
                        .requestMatchers(HttpMethod.POST, "/internal/v1/owner-activations", "/internal/v1/staff-provisionings",
                                "/internal/v1/staff/*/activation-codes").hasAuthority("SCOPE_identity.provisioning")
                        .requestMatchers("/internal/v1/grants", "/internal/v1/grants/**", "/internal/v1/business-labels/**")
                        .hasAuthority("SCOPE_identity.grants")
                        .requestMatchers(HttpMethod.GET, "/internal/v1/customer-identities/*/contact")
                        .hasAuthority("SCOPE_identity.customer-contact")
                        .anyRequest().denyAll())
                .oauth2ResourceServer(rs -> rs
                        .jwt(jwt -> jwt.decoder(decoder).jwtAuthenticationConverter(new GrowLoopJwtAuthenticationConverter()))
                        .authenticationEntryPoint(problems)
                        .accessDeniedHandler(problems));
        return common(http, problems).build();
    }

    @Bean
    @Order(2)
    SecurityFilterChain publicChain(HttpSecurity http, RSAKey signingKey, IdentityProperties properties) throws Exception {
        ProblemDetailsSecurityHandler problems = new ProblemDetailsSecurityHandler();
        NimbusJwtDecoder decoder = decoder(signingKey);
        decoder.setJwtValidator(GrowLoopJwtValidators.userTokens(properties.issuer()));
        http.authorizeHttpRequests(auth -> auth
                        .requestMatchers("/actuator/health", "/actuator/health/**", "/actuator/info", "/.well-known/jwks.json")
                        .permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/v1/auth/me").authenticated()
                        .requestMatchers(HttpMethod.POST, "/api/v1/auth/session/active-business").hasAuthority("PRINCIPAL_STAFF")
                        .requestMatchers(HttpMethod.POST, "/api/v1/auth/owner-registrations", "/api/v1/auth/login",
                                "/api/v1/auth/staff-activations", "/api/v1/auth/refresh", "/api/v1/auth/logout",
                                "/api/v1/auth/customer/otp/request", "/api/v1/auth/customer/otp/verify",
                                "/api/v1/auth/customer/refresh", "/api/v1/auth/customer/logout").permitAll()
                        .anyRequest().denyAll())
                .oauth2ResourceServer(rs -> rs
                        .jwt(jwt -> jwt.decoder(decoder).jwtAuthenticationConverter(new PrincipalTypeAuthenticationConverter()))
                        .authenticationEntryPoint(problems)
                        .accessDeniedHandler(problems));
        return common(http, problems).build();
    }

    private static HttpSecurity common(HttpSecurity http, ProblemDetailsSecurityHandler problems) throws Exception {
        return http
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .exceptionHandling(ex -> ex.authenticationEntryPoint(problems).accessDeniedHandler(problems));
    }

    static NimbusJwtDecoder decoder(RSAKey signingKey) throws JOSEException {
        return NimbusJwtDecoder.withPublicKey(signingKey.toRSAPublicKey()).signatureAlgorithm(SignatureAlgorithm.RS256).build();
    }

    /** Exposed for tests and for decoding the caller's own token where needed. */
    @Bean
    JwtDecoder userTokenDecoder(RSAKey signingKey, IdentityProperties properties) throws JOSEException {
        NimbusJwtDecoder decoder = decoder(signingKey);
        decoder.setJwtValidator(GrowLoopJwtValidators.userTokens(properties.issuer()));
        return decoder;
    }
}
