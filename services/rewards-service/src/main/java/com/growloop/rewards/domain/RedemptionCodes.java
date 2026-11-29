package com.growloop.rewards.domain;

import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Redemption codes and verification proofs (ADR-009).
 * <ul>
 *   <li>Code: 8 characters from the Crockford Base32 alphabet (no I, L, O, U), 40 bits from {@link SecureRandom}.</li>
 *   <li>Storage: only {@code HMAC-SHA256(pepper, businessId + ":" + code)} as hex; the code itself is never stored.</li>
 *   <li>Input normalization: upper case, spaces and hyphens removed, O→0, I/L→1.</li>
 *   <li>Proof: 256 random bits, base64url (43 characters); stored only as SHA-256 hex.</li>
 * </ul>
 * Comparison is an indexed equality lookup of the HMAC; there is no plaintext comparison anywhere.
 */
public final class RedemptionCodes {

    public static final String ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ";
    public static final int LENGTH = 8;

    private RedemptionCodes() {
    }

    /** A new code, without the display hyphen. */
    public static String generate(SecureRandom random) {
        char[] out = new char[LENGTH];
        for (int i = 0; i < LENGTH; i++) {
            out[i] = ALPHABET.charAt(random.nextInt(ALPHABET.length()));
        }
        return new String(out);
    }

    /** {@code XXXX-XXXX}. */
    public static String display(String code) {
        return code.substring(0, 4) + "-" + code.substring(4);
    }

    /** The canonical 8-character code, or empty when the input cannot be a code. */
    public static Optional<String> normalize(String input) {
        if (input == null) {
            return Optional.empty();
        }
        StringBuilder b = new StringBuilder(LENGTH);
        for (char c : input.toUpperCase(Locale.ROOT).toCharArray()) {
            if (c == ' ' || c == '-') {
                continue;
            }
            char mapped = switch (c) {
                case 'O' -> '0';
                case 'I', 'L' -> '1';
                default -> c;
            };
            if (ALPHABET.indexOf(mapped) < 0) {
                return Optional.empty();
            }
            b.append(mapped);
        }
        return b.length() == LENGTH ? Optional.of(b.toString()) : Optional.empty();
    }

    /** Hex HMAC-SHA256 of {@code businessId:code} under the pepper. */
    public static String lookup(String pepper, UUID businessId, String code) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(pepper.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal((businessId + ":" + code).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException | InvalidKeyException e) {
            throw new IllegalStateException(e);
        }
    }

    public static String newProof(SecureRandom random) {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
