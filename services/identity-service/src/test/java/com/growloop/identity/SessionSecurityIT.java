package com.growloop.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import jakarta.servlet.http.Cookie;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MvcResult;

/** Refresh rotation, reuse detection, CSRF/Origin, logout and JWT tampering (ADR-004, ADR-005). */
class SessionSecurityIT extends IdentityIntegrationTest {

    @Autowired
    RSAKey signingKey;

    @Test
    void refreshRotatesAndReuseRevokesTheWholeFamily() throws Exception {
        String email = uniqueEmail();
        registerOwner(email);
        MvcResult login = login(email, PASSWORD);
        Cookie first = refreshCookie(login, "__Secure-gl_rt_staff");
        String csrf = body(login).get("csrfToken").asString();

        MvcResult refreshed = refresh(first, csrf);
        assertThat(refreshed.getResponse().getStatus()).isEqualTo(200);
        Cookie second = refreshCookie(refreshed, "__Secure-gl_rt_staff");
        String csrf2 = body(refreshed).get("csrfToken").asString();
        assertThat(second.getValue()).isNotEqualTo(first.getValue());
        assertThat(csrf2).isNotEqualTo(csrf);

        // Reusing the rotated token: SESSION_REVOKED, and the newest token is revoked too.
        MvcResult reuse = refresh(first, csrf);
        assertThat(reuse.getResponse().getStatus()).isEqualTo(401);
        assertThat(body(reuse).get("code").asString()).isEqualTo("SESSION_REVOKED");
        assertThat(refresh(second, csrf2).getResponse().getStatus()).isEqualTo(401);
    }

    @Test
    void refreshRequiresAllowedOriginAndTheSessionCsrfToken() throws Exception {
        String email = uniqueEmail();
        registerOwner(email);
        MvcResult login = login(email, PASSWORD);
        Cookie cookie = refreshCookie(login, "__Secure-gl_rt_staff");
        String csrf = body(login).get("csrfToken").asString();

        mvc.perform(post("/api/v1/auth/refresh").cookie(cookie).header("X-CSRF-Token", csrf).header("Origin", "https://evil.example"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("CSRF_ORIGIN_REJECTED"));
        mvc.perform(post("/api/v1/auth/refresh").cookie(cookie).header("X-CSRF-Token", csrf))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("CSRF_ORIGIN_REJECTED"));
        mvc.perform(post("/api/v1/auth/refresh").cookie(cookie).header("Origin", ORIGIN))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("CSRF_TOKEN_INVALID"));
        mvc.perform(post("/api/v1/auth/refresh").cookie(cookie).header("Origin", ORIGIN).header("X-CSRF-Token", "wrong"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("CSRF_TOKEN_INVALID"));
        // The rejected attempts did not consume the session.
        assertThat(refresh(cookie, csrf).getResponse().getStatus()).isEqualTo(200);
    }

    @Test
    void logoutRevokesTheSessionAndClearsTheCookie() throws Exception {
        String email = uniqueEmail();
        registerOwner(email);
        MvcResult login = login(email, PASSWORD);
        Cookie cookie = refreshCookie(login, "__Secure-gl_rt_staff");
        String csrf = body(login).get("csrfToken").asString();
        MvcResult logout = mvc.perform(post("/api/v1/auth/logout").cookie(cookie).header("Origin", ORIGIN).header("X-CSRF-Token", csrf))
                .andExpect(status().isNoContent()).andReturn();
        assertThat(logout.getResponse().getHeader(HttpHeaders.SET_COOKIE)).contains("__Secure-gl_rt_staff=", "Max-Age=0");
        assertThat(refresh(cookie, csrf).getResponse().getStatus()).isEqualTo(401);
    }

    @Test
    void missingSessionIsSessionExpired() throws Exception {
        mvc.perform(post("/api/v1/auth/refresh").header("Origin", ORIGIN).header("X-CSRF-Token", "x"))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("SESSION_EXPIRED"));
    }

    @Test
    void tamperedExpiredAndMisaddressedTokensAreRejected() throws Exception {
        String email = uniqueEmail();
        registerOwner(email);
        String valid = body(login(email, PASSWORD)).get("accessToken").asString();
        assertThat(me(valid).getResponse().getStatus()).isEqualTo(200);

        RSAKey otherKey = new RSAKeyGenerator(2048).keyID(signingKey.getKeyID()).generate();
        assertUnauthorized(sign(signingKey, claims("http://identity.test", "growloop-api", Instant.now().plusSeconds(600))).replace(".", ".x"));
        assertUnauthorized(sign(otherKey, claims("http://identity.test", "growloop-api", Instant.now().plusSeconds(600))));
        assertUnauthorized(sign(signingKey, claims("http://identity.test", "growloop-api", Instant.now().minusSeconds(600))));
        assertUnauthorized(sign(signingKey, claims("http://identity.test", "other-api", Instant.now().plusSeconds(600))));
        assertUnauthorized(sign(signingKey, claims("http://evil.test", "growloop-api", Instant.now().plusSeconds(600))));
        SignedJWT hs256 = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256),
                claims("http://identity.test", "growloop-api", Instant.now().plusSeconds(600)));
        hs256.sign(new MACSigner("0123456789abcdef0123456789abcdef0123456789abcdef"));
        assertUnauthorized(hs256.serialize());
        // A valid token with an unknown principal type (e.g. a service token) is not a user token.
        assertUnauthorized(sign(signingKey, new JWTClaimsSet.Builder(claims("http://identity.test", "growloop-api",
                Instant.now().plusSeconds(600))).claim("principal_type", "SERVICE").build()));
    }

    private void assertUnauthorized(String token) throws Exception {
        mvc.perform(get("/api/v1/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
    }

    private static JWTClaimsSet claims(String issuer, String audience, Instant expiry) {
        Instant now = Instant.now();
        return new JWTClaimsSet.Builder().issuer(issuer).audience(List.of(audience)).subject(UUID.randomUUID().toString())
                .issueTime(Date.from(expiry.minusSeconds(900))).notBeforeTime(Date.from(expiry.minusSeconds(900)))
                .expirationTime(Date.from(expiry)).jwtID(UUID.randomUUID().toString())
                .claim("principal_type", "STAFF").claim("authorities", List.of("ROLE_OWNER"))
                .claim("auth_time", now.getEpochSecond()).build();
    }

    private static String sign(RSAKey key, JWTClaimsSet claims) throws Exception {
        SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.getKeyID()).build(), claims);
        jwt.sign(new RSASSASigner(key));
        return jwt.serialize();
    }

    private MvcResult refresh(Cookie cookie, String csrf) throws Exception {
        return mvc.perform(post("/api/v1/auth/refresh").cookie(cookie).header("Origin", ORIGIN).header("X-CSRF-Token", csrf)).andReturn();
    }

}
