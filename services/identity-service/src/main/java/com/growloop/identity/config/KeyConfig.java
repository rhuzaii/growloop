package com.growloop.identity.config;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.RSAPublicKeySpec;
import java.util.Arrays;
import java.util.Base64;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

/**
 * RS256 signing key (ADR-005 §1). Loaded from a PKCS#8 PEM file (JWT_PRIVATE_KEY_PATH); outside the {@code prod}
 * profile an ephemeral development key is generated when no file is configured. {@code prod} refuses to start
 * without a key file.
 */
@Configuration(proxyBeanMethods = false)
public class KeyConfig {

    private static final Logger log = LoggerFactory.getLogger(KeyConfig.class);

    @Bean
    RSAKey signingKey(IdentityProperties properties, Environment environment) throws Exception {
        String path = properties.keys().privateKeyPath();
        String keyId = properties.keys().keyId();
        if (path == null || path.isBlank()) {
            if (Arrays.asList(environment.getActiveProfiles()).contains("prod")) {
                throw new IllegalStateException("JWT_PRIVATE_KEY_PATH is required in the prod profile");
            }
            log.warn("No JWT_PRIVATE_KEY_PATH configured: generated an ephemeral development signing key (tokens do not survive restarts)");
            return new RSAKeyGenerator(2048).keyUse(KeyUse.SIGNATURE).keyID(keyId).generate();
        }
        return load(Path.of(path), keyId);
    }

    @Bean
    JwtEncoder jwtEncoder(RSAKey signingKey) {
        return new NimbusJwtEncoder(new ImmutableJWKSet<>(new JWKSet(signingKey)));
    }

    private static RSAKey load(Path path, String keyId) throws IOException, JOSEException {
        String pem = Files.readString(path).replaceAll("-----(BEGIN|END) PRIVATE KEY-----", "").replaceAll("\\s", "");
        try {
            KeyFactory factory = KeyFactory.getInstance("RSA");
            RSAPrivateCrtKey privateKey = (RSAPrivateCrtKey) factory.generatePrivate(
                    new PKCS8EncodedKeySpec(Base64.getDecoder().decode(pem)));
            RSAPublicKey publicKey = (RSAPublicKey) factory.generatePublic(
                    new RSAPublicKeySpec(privateKey.getModulus(), privateKey.getPublicExponent()));
            if (publicKey.getModulus().bitLength() < 2048) {
                throw new IllegalStateException("RSA signing key must be at least 2048 bits");
            }
            return new RSAKey.Builder(publicKey).privateKey(privateKey).keyUse(KeyUse.SIGNATURE).keyID(keyId).build();
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException("Invalid RSA private key at JWT_PRIVATE_KEY_PATH", e);
        }
    }
}
