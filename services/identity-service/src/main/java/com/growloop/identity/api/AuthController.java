package com.growloop.identity.api;

import com.growloop.identity.api.Dtos.ActiveBusinessRequest;
import com.growloop.identity.api.Dtos.LoginRequest;
import com.growloop.identity.api.Dtos.MeResponse;
import com.growloop.identity.api.Dtos.OwnerRegistrationRequest;
import com.growloop.identity.api.Dtos.OwnerRegistrationResponse;
import com.growloop.identity.api.Dtos.StaffActivationRequest;
import com.growloop.identity.api.Dtos.TokenResponse;
import com.growloop.identity.persistence.IdentityEntity;
import com.growloop.identity.service.LoginService;
import com.growloop.identity.service.OwnerRegistrationService;
import com.growloop.identity.service.SessionService;
import com.growloop.identity.service.StaffService;
import com.growloop.platform.security.GrowLoopPrincipal;
import jakarta.validation.Valid;
import java.time.Instant;
import java.util.List;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Owner/staff authentication and sessions (contracts/identity/openapi.yaml). */
@RestController
@RequestMapping("/api/v1/auth")
class AuthController {

    private final OwnerRegistrationService registrations;
    private final LoginService logins;
    private final SessionService sessions;
    private final StaffService staff;

    AuthController(OwnerRegistrationService registrations, LoginService logins, SessionService sessions, StaffService staff) {
        this.registrations = registrations;
        this.logins = logins;
        this.sessions = sessions;
        this.staff = staff;
    }

    @PostMapping("/owner-registrations")
    ResponseEntity<OwnerRegistrationResponse> ownerRegistration(@Valid @RequestBody OwnerRegistrationRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(registrations.start(request));
    }

    @PostMapping("/login")
    ResponseEntity<TokenResponse> login(@Valid @RequestBody LoginRequest request) {
        IdentityEntity identity = logins.authenticate(request.email(), request.password());
        return SessionCookies.withSession(sessions.startStaffSession(identity, Instant.now()));
    }

    @PostMapping("/staff-activations")
    ResponseEntity<Void> activateStaff(@Valid @RequestBody StaffActivationRequest request) {
        staff.activate(request);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/refresh")
    ResponseEntity<TokenResponse> refresh(@CookieValue(name = SessionCookies.STAFF, required = false) String token,
            @RequestHeader(name = "X-CSRF-Token", required = false) String csrf,
            @RequestHeader(name = HttpHeaders.ORIGIN, required = false) String origin) {
        return SessionCookies.withSession(sessions.refresh(IdentityEntity.STAFF, token, csrf, origin));
    }

    @PostMapping("/logout")
    ResponseEntity<Void> logout(@CookieValue(name = SessionCookies.STAFF, required = false) String token,
            @RequestHeader(name = "X-CSRF-Token", required = false) String csrf,
            @RequestHeader(name = HttpHeaders.ORIGIN, required = false) String origin) {
        sessions.logout(IdentityEntity.STAFF, token, csrf, origin);
        return ResponseEntity.noContent().header(HttpHeaders.SET_COOKIE, SessionCookies.clear(SessionCookies.STAFF)).build();
    }

    @PostMapping("/customer/refresh")
    ResponseEntity<TokenResponse> customerRefresh(@CookieValue(name = SessionCookies.CUSTOMER, required = false) String token,
            @RequestHeader(name = "X-CSRF-Token", required = false) String csrf,
            @RequestHeader(name = HttpHeaders.ORIGIN, required = false) String origin) {
        return SessionCookies.withSession(sessions.refresh(IdentityEntity.CUSTOMER, token, csrf, origin));
    }

    @PostMapping("/customer/logout")
    ResponseEntity<Void> customerLogout(@CookieValue(name = SessionCookies.CUSTOMER, required = false) String token,
            @RequestHeader(name = "X-CSRF-Token", required = false) String csrf,
            @RequestHeader(name = HttpHeaders.ORIGIN, required = false) String origin) {
        sessions.logout(IdentityEntity.CUSTOMER, token, csrf, origin);
        return ResponseEntity.noContent().header(HttpHeaders.SET_COOKIE, SessionCookies.clear(SessionCookies.CUSTOMER)).build();
    }

    @PostMapping("/session/active-business")
    ResponseEntity<TokenResponse> selectBusiness(@Valid @RequestBody ActiveBusinessRequest request,
            @CookieValue(name = SessionCookies.STAFF, required = false) String token) {
        GrowLoopPrincipal principal = GrowLoopPrincipal.require();
        return SessionCookies.withSession(sessions.selectBusiness(principal.subjectId(), request.businessId(), token));
    }

    @GetMapping("/me")
    MeResponse me() {
        GrowLoopPrincipal p = GrowLoopPrincipal.require();
        List<Dtos.Membership> memberships = p.isStaff() ? sessions.memberships(p.subjectId()) : List.of();
        return new MeResponse(p.subjectId(), p.type().name(), p.businessId(), p.role(), memberships);
    }
}
