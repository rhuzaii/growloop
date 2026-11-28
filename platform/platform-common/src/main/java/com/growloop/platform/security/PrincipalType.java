package com.growloop.platform.security;

/** Value of the {@code principal_type} JWT claim (ADR-004, ADR-005). */
public enum PrincipalType {
    STAFF,
    CUSTOMER,
    SERVICE
}
