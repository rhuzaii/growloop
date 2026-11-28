package com.growloop.identity.config;

import com.growloop.platform.security.GrowLoopClaims;
import com.growloop.platform.security.GrowLoopJwtAuthenticationConverter;
import java.util.ArrayList;
import java.util.List;
import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

/** GrowLoop authorities plus {@code PRINCIPAL_<type>}, so unscoped staff tokens can reach active-business selection. */
class PrincipalTypeAuthenticationConverter implements Converter<Jwt, AbstractAuthenticationToken> {

    private final GrowLoopJwtAuthenticationConverter delegate = new GrowLoopJwtAuthenticationConverter();

    @Override
    public AbstractAuthenticationToken convert(Jwt jwt) {
        List<GrantedAuthority> authorities = new ArrayList<>(delegate.convert(jwt).getAuthorities());
        authorities.add(new SimpleGrantedAuthority("PRINCIPAL_" + jwt.getClaimAsString(GrowLoopClaims.PRINCIPAL_TYPE)));
        return new JwtAuthenticationToken(jwt, authorities, jwt.getSubject());
    }
}
