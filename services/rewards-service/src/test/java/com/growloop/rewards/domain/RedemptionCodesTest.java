package com.growloop.rewards.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.security.SecureRandom;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class RedemptionCodesTest {

    private static final String PEPPER = "pepper-0123456789abcdef0123456789abcdef";

    @Test
    void codesAreEightCrockfordCharactersFromSecureRandom() {
        SecureRandom random = new SecureRandom();
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 2000; i++) {
            String code = RedemptionCodes.generate(random);
            assertThat(code).hasSize(8).matches("[0-9A-HJKMNP-TV-Z]{8}");
            seen.add(code);
        }
        assertThat(seen).hasSizeGreaterThan(1990); // 40 bits: collisions in 2000 draws are practically impossible
        assertThat(RedemptionCodes.ALPHABET).doesNotContain("I", "L", "O", "U").hasSize(32);
    }

    @Test
    void displayAddsTheHyphen() {
        assertThat(RedemptionCodes.display("7K3MQ9TX")).isEqualTo("7K3M-Q9TX");
    }

    @Test
    void normalizationAcceptsHumanInputAndRejectsEverythingElse() {
        assertThat(RedemptionCodes.normalize("7k3m-q9tx")).contains("7K3MQ9TX");
        assertThat(RedemptionCodes.normalize(" 7K3M Q9TX ")).contains("7K3MQ9TX");
        assertThat(RedemptionCodes.normalize("OIL0-1234")).contains("0110" + "1234");
        assertThat(RedemptionCodes.normalize("7K3M-Q9T")).isEmpty();
        assertThat(RedemptionCodes.normalize("7K3M-Q9TXX")).isEmpty();
        assertThat(RedemptionCodes.normalize("7K3M-Q9TU")).isEmpty(); // U is not in the alphabet
        assertThat(RedemptionCodes.normalize("7K3M_Q9TX")).isEmpty();
        assertThat(RedemptionCodes.normalize(null)).isEmpty();
    }

    @Test
    void lookupIsAnHmacBoundToTheBusinessAndPepper() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        String lookup = RedemptionCodes.lookup(PEPPER, a, "7K3MQ9TX");
        assertThat(lookup).hasSize(64).matches("[0-9a-f]{64}").doesNotContain("7K3MQ9TX");
        assertThat(RedemptionCodes.lookup(PEPPER, a, "7K3MQ9TX")).isEqualTo(lookup);
        assertThat(RedemptionCodes.lookup(PEPPER, b, "7K3MQ9TX")).isNotEqualTo(lookup);
        assertThat(RedemptionCodes.lookup(PEPPER + "x", a, "7K3MQ9TX")).isNotEqualTo(lookup);
        assertThat(RedemptionCodes.lookup(PEPPER, a, "7K3MQ9TY")).isNotEqualTo(lookup);
    }

    @Test
    void proofsAre256BitAndStoredOnlyAsHashes() {
        String proof = RedemptionCodes.newProof(new SecureRandom());
        assertThat(proof).hasSize(43).matches("[A-Za-z0-9_-]{43}");
        assertThat(RedemptionCodes.newProof(new SecureRandom())).isNotEqualTo(proof);
        assertThat(RedemptionCodes.sha256(proof)).hasSize(64).isNotEqualTo(proof);
    }
}
