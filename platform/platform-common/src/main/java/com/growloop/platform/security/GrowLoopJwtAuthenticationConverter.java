package com.growloop.platform.security;

import java.util.ArrayList;
import java.util.List;
import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

/**
 * Maps GrowLoop JWTs to Spring Security authorities: {@code authorities} claim values (ROLE_OWNER, ROLE_CUSTOMER,
 * ROLE_SERVICE, ...) as-is and every {@code scope} value as {@code SCOPE_<scope>}.
 */
public class GrowLoopJwtAuthenticationConverter implements Converter<Jwt, AbstractAuthenticationToken> {

    @Override
    public AbstractAuthenticationToken convert(Jwt jwt) {
        List<GrantedAuthority> granted = new ArrayList<>();
        List<String> authorities = jwt.getClaimAsStringList(GrowLoopClaims.AUTHORITIES);
        if (authorities != null) {
            authorities.forEach(a -> granted.add(new SimpleGrantedAuthority(a)));
        }
        String scope = jwt.getClaimAsString(GrowLoopClaims.SCOPE);
        if (scope != null && !scope.isBlank()) {
            for (String s : scope.trim().split("\\s+")) {
                granted.add(new SimpleGrantedAuthority("SCOPE_" + s));
            }
        }
        return new JwtAuthenticationToken(jwt, granted, jwt.getSubject());
    }
}
