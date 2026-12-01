package edu.cpsc488.brainfeed;

import org.junit.jupiter.api.Test;

import java.util.Base64;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// Checks how App reads MFA_ENCRYPTION_KEY from .env.
class MfaKeyTest {

    @Test
    void a32ByteBase64KeyIsDecoded() {
        byte[] key = new byte[32];
        key[31] = 9;
        assertArrayEquals(key, App.decodeMfaKey("  " + Base64.getEncoder().encodeToString(key) + "  "));
    }

    @Test
    void anyOtherLengthStopsStartup() {
        // an AES-256 key is exactly 32 bytes; a pasted pepper of 48 bytes is a mistake too
        for (int length : new int[]{0, 16, 31, 33, 48}) {
            String fromEnv = Base64.getEncoder().encodeToString(new byte[length]);
            IllegalStateException e = assertThrows(IllegalStateException.class, () -> App.decodeMfaKey(fromEnv));
            assertTrue(e.getMessage().contains("MFA_ENCRYPTION_KEY"));
        }
    }

    @Test
    void notBase64StopsStartup() {
        assertThrows(IllegalStateException.class, () -> App.decodeMfaKey("this is not base64!"));
    }
}
