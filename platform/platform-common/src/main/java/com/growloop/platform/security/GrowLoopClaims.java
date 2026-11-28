package com.growloop.platform.security;

/** JWT claim names and fixed values shared by every service (ADR-004). */
public final class GrowLoopClaims {

    public static final String PRINCIPAL_TYPE = "principal_type";
    public static final String AUTHORITIES = "authorities";
    public static final String BUSINESS_ID = "business_id";
    public static final String AUTH_TIME = "auth_time";
    public static final String SCOPE = "scope";
    /** Audience of every user access token. Service tokens use the target service id instead. */
    public static final String USER_AUDIENCE = "growloop-api";

    private GrowLoopClaims() {
    }
}
