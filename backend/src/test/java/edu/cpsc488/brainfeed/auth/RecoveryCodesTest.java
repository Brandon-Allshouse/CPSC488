package edu.cpsc488.brainfeed.auth;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// One-time recovery codes (NIST SP 800-63B look-up secrets, OWASP ASVS 2.6).
class RecoveryCodesTest {

    final RecoveryCodes codes = new RecoveryCodes(TestMfa.PEPPER);

    @Test
    void tenDifferentCodesOf120Bits() {
        List<String> generated = RecoveryCodes.generate();
        assertEquals(10, generated.size());
        assertEquals(10, new HashSet<>(generated).size());
        for (String code : generated) {
            // six groups of four base32 characters: 24 x 5 = 120 bits
            assertTrue(code.matches("^[a-z2-7]{4}(-[a-z2-7]{4}){5}$"), code);
        }
    }

    @Test
    void typedCodesAreForgivingAboutCaseSpacesAndDashes() {
        String code = RecoveryCodes.generate().get(0);
        String plain = code.replace("-", "");
        assertEquals(Optional.of(plain), RecoveryCodes.normalize(code));
        assertEquals(Optional.of(plain), RecoveryCodes.normalize(code.toUpperCase()));
        assertEquals(Optional.of(plain), RecoveryCodes.normalize(code.replace("-", " ")));
        assertEquals(Optional.of(plain), RecoveryCodes.normalize(plain));
        assertEquals(codes.hash(code), codes.hash(plain.toUpperCase()));
    }

    @Test
    void anythingElseIsNotARecoveryCode() {
        assertTrue(RecoveryCodes.normalize("123456").isEmpty());
        assertTrue(RecoveryCodes.normalize("abcd-efgh-ijkl-mnop-qrst-uvw").isEmpty());
        assertTrue(RecoveryCodes.normalize("abcd-efgh-ijkl-mnop-qrst-uvwxy").isEmpty());
        // 0, 1, 8 and 9 aren't in the alphabet
        assertTrue(RecoveryCodes.normalize("abcd-efgh-ijkl-mnop-qrst-uvw1").isEmpty());
        assertTrue(RecoveryCodes.normalize("a".repeat(65)).isEmpty());
        assertTrue(RecoveryCodes.normalize(null).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> codes.hash("123456"));
    }

    @Test
    void theStoredHashIsKeyedHexAndNeverTheCode() {
        String code = RecoveryCodes.generate().get(0);
        String hash = codes.hash(code);
        assertTrue(hash.matches("^[0-9a-f]{64}$"));
        assertFalse(hash.contains(code.replace("-", "")));
        assertEquals(hash, codes.hash(code));
        // a different pepper gives a different hash, so a stolen database can't be checked alone
        byte[] otherPepper = new byte[32];
        otherPepper[0] = 1;
        assertNotEquals(hash, new RecoveryCodes(otherPepper).hash(code));
    }

    @Test
    void aShortPepperIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> new RecoveryCodes(new byte[16]));
    }
}
