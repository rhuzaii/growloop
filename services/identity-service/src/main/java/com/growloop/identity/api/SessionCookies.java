package com.growloop.identity.api;

import com.growloop.identity.persistence.IdentityEntity;
import com.growloop.identity.service.SessionService.Authenticated;
import java.time.Duration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;

/** Refresh cookies (ADR-005 §3): __Secure- prefix, HttpOnly, Secure, SameSite=Strict, Path=/api/v1/auth, host-only. */
final class SessionCookies {

    static final String STAFF = "__Secure-gl_rt_staff";
    static final String CUSTOMER = "__Secure-gl_rt_cust";
    private static final String PATH = "/api/v1/auth";

    private SessionCookies() {
    }

    static ResponseEntity<Dtos.TokenResponse> withSession(Authenticated auth) {
        String name = IdentityEntity.STAFF.equals(auth.principalType()) ? STAFF : CUSTOMER;
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, cookie(name, auth.refreshToken(), auth.cookieMaxAge()).toString())
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(auth.body());
    }

    static String clear(String name) {
        return cookie(name, "", Duration.ZERO).toString();
    }

    private static ResponseCookie cookie(String name, String value, Duration maxAge) {
        return ResponseCookie.from(name, value).httpOnly(true).secure(true).sameSite("Strict").path(PATH).maxAge(maxAge).build();
    }
}
