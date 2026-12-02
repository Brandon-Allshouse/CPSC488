package edu.cpsc488.brainfeed.auth;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// These only test reading Have I Been Pwned's response, so they don't call the internet.
class BreachedPasswordCheckerTest {

    @Test
    void sha1IsUppercaseHex() {
        // known SHA-1 of "password", which is what the API expects
        assertEquals("5BAA61E4C9B93F3F0682250B6CF8331B7EE68FD8", BreachedPasswordChecker.sha1Hex("password"));
    }

    @Test
    void findsOurSuffixInTheResponse() {
        String body = "0018A45C4D1DEF81644B54AB7F969B88D65:1\r\n1E4C9B93F3F0682250B6CF8331B7EE68FD8:9545824\r\n";
        assertTrue(BreachedPasswordChecker.foundInRange(body, "1E4C9B93F3F0682250B6CF8331B7EE68FD8"));
    }

    @Test
    void suffixMatchIgnoresCase() {
        assertTrue(BreachedPasswordChecker.foundInRange("ABCDEF:3", "abcdef"));
    }

    @Test
    void aNormalReplyIsReadInFull() throws Exception {
        String body = "ABCDEF:3\r\n123456:0\r\n";
        assertEquals(Optional.of(body), BreachedPasswordChecker.readCapped(stream(body), 1_000));
        assertEquals(Optional.of(body), BreachedPasswordChecker.readCapped(stream(body), body.length()));
    }

    @Test
    void aReplyOverTheCapIsDropped() throws Exception {
        // the check then fails open, like when the service is down
        assertEquals(Optional.empty(), BreachedPasswordChecker.readCapped(stream("x".repeat(101)), 100));
    }

    @Test
    void theStreamIsNotReadFarPastTheCap() throws Exception {
        ByteArrayInputStream huge = new ByteArrayInputStream(new byte[10_000]);
        BreachedPasswordChecker.readCapped(huge, 100);
        // only one byte past the cap, so a giant reply never ends up in memory
        assertEquals(10_000 - 101, huge.available());
    }

    private static ByteArrayInputStream stream(String text) {
        return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void notInTheResponseMeansNotBreached() {
        assertFalse(BreachedPasswordChecker.foundInRange("0018A45C4D1DEF81644B54AB7F969B88D65:1", "1E4C9B93F3F0682250B6CF8331B7EE68FD8"));
    }

    @Test
    void paddingLinesDontCount() {
        // the API adds fake lines with a count of 0 so nobody watching can tell how many real matches there were
        assertFalse(BreachedPasswordChecker.foundInRange("ABCDEF:0", "ABCDEF"));
    }

    @Test
    void linesWithoutACountAreSkipped() {
        assertFalse(BreachedPasswordChecker.foundInRange("ABCDEF\nnot a line\n", "ABCDEF"));
    }

    @Test
    void aGarbledCountIsAnError() {
        // test() catches this and skips the check (fails open), it doesn't crash the sign-up
        assertThrows(NumberFormatException.class, () -> BreachedPasswordChecker.foundInRange("ABCDEF:lots", "ABCDEF"));
    }

    @Test
    void emptyResponseIsNotBreached() {
        assertFalse(BreachedPasswordChecker.foundInRange("", "ABCDEF"));
    }
}
