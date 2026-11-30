package com.growloop.rewards.config;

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
 * Role rules of contracts/rewards/openapi.yaml (ADR-011 §3). Enforced here and again in the services; the business is
 * always the token's business_id and a customer always the token's sub. Literal paths come before {rewardId} paths.
 */
@Configuration(proxyBeanMethods = false)
public class SecurityConfig {

    private static final String[] MANAGERS = {"ROLE_OWNER", "ROLE_MANAGER"};
    private static final String[] BUSINESS_USERS = {"ROLE_OWNER", "ROLE_MANAGER", "ROLE_STAFF"};
    private static final String CUSTOMER = "ROLE_CUSTOMER";

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, JwtDecoder decoder) throws Exception {
        ProblemDetailsSecurityHandler problems = new ProblemDetailsSecurityHandler();
        http.authorizeHttpRequests(auth -> auth
                        .requestMatchers("/actuator/health", "/actuator/health/**", "/actuator/info").permitAll()
                        // Metrics stay on the service port; the Gateway never routes /actuator/**.
                        .requestMatchers(HttpMethod.GET, "/actuator/metrics", "/actuator/metrics/**").permitAll()
                        // Customer: wallet, own redemptions, notifications
                        .requestMatchers("/api/v1/rewards/me/**").hasAuthority(CUSTOMER)
                        // Staff verification and business redemptions
                        .requestMatchers(HttpMethod.POST, "/api/v1/rewards/redemptions/verify", "/api/v1/rewards/redemptions/*/redeem")
                        .hasAnyAuthority(BUSINESS_USERS)
                        .requestMatchers(HttpMethod.GET, "/api/v1/rewards/redemptions/*").hasAnyAuthority(BUSINESS_USERS)
                        .requestMatchers(HttpMethod.GET, "/api/v1/rewards/redemptions").hasAnyAuthority(MANAGERS)
                        .requestMatchers(HttpMethod.GET, "/api/v1/rewards/summary").hasAnyAuthority(BUSINESS_USERS)
                        // Catalogue
                        .requestMatchers(HttpMethod.GET, "/api/v1/rewards", "/api/v1/rewards/*")
                        .hasAnyAuthority("ROLE_OWNER", "ROLE_MANAGER", "ROLE_STAFF", CUSTOMER)
                        .requestMatchers(HttpMethod.POST, "/api/v1/rewards/*/redemptions").hasAuthority(CUSTOMER)
                        .requestMatchers(HttpMethod.GET, "/api/v1/rewards/*/versions").hasAnyAuthority(MANAGERS)
                        .requestMatchers(HttpMethod.POST, "/api/v1/rewards", "/api/v1/rewards/*/activate", "/api/v1/rewards/*/deactivate",
                                "/api/v1/rewards/*/archive").hasAnyAuthority(MANAGERS)
                        .requestMatchers(HttpMethod.PUT, "/api/v1/rewards/*").hasAnyAuthority(MANAGERS)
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
    JwtDecoder jwtDecoder(RewardsProperties properties) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(properties.jwksUri()).jwsAlgorithm(SignatureAlgorithm.RS256).build();
        decoder.setJwtValidator(GrowLoopJwtValidators.userTokens(properties.issuer()));
        return decoder;
    }
}
