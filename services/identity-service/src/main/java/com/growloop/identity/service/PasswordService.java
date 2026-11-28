package com.growloop.identity.service;

import com.growloop.platform.web.ApiException;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.stereotype.Component;

/** Argon2id hashing (06 §6) and the password policy (12–128 characters, not a common password, not the email). */
@Component
public class PasswordService {

    private final Argon2PasswordEncoder encoder = Argon2PasswordEncoder.defaultsForSpringSecurity_v5_8();
    private final Set<String> commonPasswords;
    /** Hash of a random value, verified on unknown accounts so timing does not reveal whether an account exists. */
    private final String dummyHash;

    public PasswordService() throws IOException {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                new ClassPathResource("common-passwords.txt").getInputStream(), StandardCharsets.UTF_8))) {
            commonPasswords = reader.lines().map(String::trim).filter(l -> !l.isEmpty())
                    .map(l -> l.toLowerCase(Locale.ROOT)).collect(Collectors.toUnmodifiableSet());
        }
        dummyHash = encoder.encode(Secrets.randomToken(16));
    }

    public String hash(String rawPassword) {
        return encoder.encode(rawPassword);
    }

    public boolean matches(String rawPassword, String hash) {
        return hash != null && encoder.matches(rawPassword, hash);
    }

    public void burnTime(String rawPassword) {
        encoder.matches(rawPassword, dummyHash);
    }

    public void validate(String rawPassword, String email) {
        int length = rawPassword == null ? 0 : rawPassword.codePointCount(0, rawPassword.length());
        if (length < 12 || length > 128) {
            throw weak("Password must be 12 to 128 characters.");
        }
        String lower = rawPassword.toLowerCase(Locale.ROOT);
        if (commonPasswords.contains(lower) || (email != null && lower.equals(email.toLowerCase(Locale.ROOT)))) {
            throw weak("Password is too common or matches the email address.");
        }
    }

    private static ApiException weak(String detail) {
        return new ApiException(HttpStatus.BAD_REQUEST, "PASSWORD_POLICY_VIOLATION", "Password rejected", detail);
    }
}
