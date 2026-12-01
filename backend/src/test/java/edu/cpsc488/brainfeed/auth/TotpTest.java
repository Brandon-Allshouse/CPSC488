package edu.cpsc488.brainfeed.auth;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.OptionalLong;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

// Authenticator app codes (RFC 6238).
class TotpTest {

    // The SHA-1 seed from RFC 6238 Appendix B.
    static final byte[] RFC_SECRET = "12345678901234567890".getBytes(StandardCharsets.US_ASCII);

    @Test
    void matchesTheRfc6238TestVectors() {
        // Appendix B lists 8-digit codes for SHA-1
        String[][] vectors = {
                {"59", "94287082"},
                {"1111111109", "07081804"},
                {"1111111111", "14050471"},
                {"1234567890", "89005924"},
                {"2000000000", "69279037"},
                {"20000000000", "65353130"},
        };
        for (String[] vector : vectors) {
            long step = Totp.stepAt(Instant.ofEpochSecond(Long.parseLong(vector[0])));
            assertEquals(vector[1], Totp.code(RFC_SECRET, step, 8), "time " + vector[0]);
            // 6 digits are the same number mod 10^6, which is what the apps show
            assertEquals(vector[1].substring(2), Totp.code(RFC_SECRET, step), "time " + vector[0]);
        }
    }

    @Test
    void stepsAreThirtySeconds() {
        assertEquals(0, Totp.stepAt(Instant.ofEpochSecond(29)));
        assertEquals(1, Totp.stepAt(Instant.ofEpochSecond(30)));
        assertEquals(37037036, Totp.stepAt(Instant.ofEpochSecond(1111111109)));
    }

    @Test
    void acceptsOneStepOfDriftEitherSide() {
        long now = 1_000_000;
        for (long drift = -1; drift <= 1; drift++) {
            String code = Totp.code(RFC_SECRET, now + drift);
            assertEquals(OptionalLong.of(now + drift), Totp.matchingStep(RFC_SECRET, code, now), "drift " + drift);
        }
    }

    @Test
    void refusesCodesTwoStepsAwayOrMore() {
        long now = 1_000_000;
        for (long drift : new long[]{-3, -2, 2, 3}) {
            String code = Totp.code(RFC_SECRET, now + drift);
            // a code can repeat by chance; skip those, since then it's also a right code for now
            boolean collides = false;
            for (long near = now - 1; near <= now + 1; near++) {
                collides |= code.equals(Totp.code(RFC_SECRET, near));
            }
            if (!collides) {
                assertTrue(Totp.matchingStep(RFC_SECRET, code, now).isEmpty(), "drift " + drift);
            }
        }
    }

    @Test
    void refusesWrongAndMalformedCodes() {
        long now = 1_000_000;
        String right = Totp.code(RFC_SECRET, now);
        String wrong = String.format("%06d", (Integer.parseInt(right) + 1) % 1_000_000);
        assertTrue(Totp.matchingStep(RFC_SECRET, wrong, now).isEmpty());
        assertTrue(Totp.matchingStep(RFC_SECRET, right.substring(1), now).isEmpty());
        assertTrue(Totp.matchingStep(RFC_SECRET, right + "0", now).isEmpty());
        assertTrue(Totp.matchingStep(RFC_SECRET, "", now).isEmpty());
        assertTrue(Totp.matchingStep(RFC_SECRET, "12345a", now).isEmpty());
    }

    @Test
    void codesKeepTheirLeadingZeros() {
        // about one code in ten is below 100000, and the apps still show all six digits
        int startingWithZero = 0;
        for (long step = 0; step < 2000; step++) {
            String code = Totp.code(RFC_SECRET, step);
            assertEquals(6, code.length());
            if (code.charAt(0) == '0') {
                startingWithZero++;
            }
        }
        assertTrue(startingWithZero > 0);
    }

    @Test
    void newSecretsAre160RandomBits() {
        byte[] first = Totp.newSecret();
        assertEquals(20, first.length);
        assertNotEquals(Totp.base32(first), Totp.base32(Totp.newSecret()));
        assertEquals(32, Totp.base32(first).length());
    }

    @Test
    void base32MatchesRfc4648() {
        // RFC 4648 section 10, without the padding the apps don't want
        assertEquals("", Totp.base32(new byte[0]));
        assertEquals("MY", Totp.base32("f".getBytes(StandardCharsets.US_ASCII)));
        assertEquals("MZXW6", Totp.base32("foo".getBytes(StandardCharsets.US_ASCII)));
        assertEquals("MZXW6YTBOI", Totp.base32("foobar".getBytes(StandardCharsets.US_ASCII)));
        assertEquals("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ", Totp.base32(RFC_SECRET));
        byte[] secret = Totp.newSecret();
        assertArrayEquals(secret, fromBase32(Totp.base32(secret)));
    }

    @Test
    void theUriIsWhatAuthenticatorAppsRead() {
        String uri = Totp.uri("test+1@sru.edu", RFC_SECRET);
        assertEquals("otpauth://totp/BrainFeed:test%2B1%40sru.edu?secret=GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"
                + "&issuer=BrainFeed&algorithm=SHA1&digits=6&period=30", uri);
    }

    /** Decodes what Totp.base32 writes, like an authenticator app does. */
    static byte[] fromBase32(String text) {
        String alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
        byte[] out = new byte[text.length() * 5 / 8];
        int buffer = 0;
        int bits = 0;
        int index = 0;
        for (char c : text.toCharArray()) {
            buffer = (buffer << 5) | alphabet.indexOf(c);
            bits += 5;
            if (bits >= 8) {
                out[index++] = (byte) (buffer >>> (bits - 8));
                bits -= 8;
            }
        }
        return out;
    }
}
