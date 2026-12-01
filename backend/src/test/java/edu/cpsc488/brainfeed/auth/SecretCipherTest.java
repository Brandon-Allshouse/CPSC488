package edu.cpsc488.brainfeed.auth;

import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

// Authenticator secrets are encrypted at rest with AES-256-GCM (SECURITY.md, "Two-step verification").
class SecretCipherTest {

    final SecretCipher cipher = new SecretCipher(TestMfa.KEY);
    final byte[] secret = Totp.newSecret();

    @Test
    void decryptsWhatItEncrypted() {
        byte[] stored = cipher.encrypt(secret, 7);
        assertArrayEquals(secret, cipher.decrypt(stored, 7));
        // the size R__schema.sql's user_mfa_secret_size expects
        assertEquals(49, stored.length);
        assertEquals(49, SecretCipher.storedLength(Totp.SECRET_BYTES));
    }

    @Test
    void theStoredBytesDontContainTheSecret() {
        byte[] stored = cipher.encrypt(secret, 7);
        for (int i = 0; i + secret.length <= stored.length; i++) {
            assertFalse(Arrays.equals(secret, Arrays.copyOfRange(stored, i, i + secret.length)));
        }
    }

    @Test
    void everyEncryptionUsesAFreshNonce() {
        byte[] first = cipher.encrypt(secret, 7);
        byte[] second = cipher.encrypt(secret, 7);
        assertFalse(Arrays.equals(Arrays.copyOfRange(first, 1, 13), Arrays.copyOfRange(second, 1, 13)));
        assertFalse(Arrays.equals(first, second));
    }

    @Test
    void anyChangedByteIsRefused() {
        byte[] stored = cipher.encrypt(secret, 7);
        // version byte, nonce, ciphertext and tag
        for (int i = 0; i < stored.length; i++) {
            byte[] tampered = stored.clone();
            tampered[i] ^= 1;
            assertThrows(IllegalStateException.class, () -> cipher.decrypt(tampered, 7), "byte " + i);
        }
    }

    @Test
    void aSecretMovedToAnotherUserIsRefused() {
        byte[] stored = cipher.encrypt(secret, 7);
        assertThrows(IllegalStateException.class, () -> cipher.decrypt(stored, 8));
    }

    @Test
    void anotherKeyCantDecryptIt() {
        byte[] stored = cipher.encrypt(secret, 7);
        assertThrows(IllegalStateException.class, () -> new SecretCipher(new byte[32]).decrypt(stored, 7));
    }

    @Test
    void cutOrEmptyDataIsRefused() {
        byte[] stored = cipher.encrypt(secret, 7);
        assertThrows(IllegalStateException.class, () -> cipher.decrypt(Arrays.copyOf(stored, 20), 7));
        assertThrows(IllegalStateException.class, () -> cipher.decrypt(new byte[0], 7));
        assertThrows(IllegalStateException.class, () -> cipher.decrypt(null, 7));
    }

    @Test
    void theKeyMustBeExactly32Bytes() {
        assertThrows(IllegalArgumentException.class, () -> new SecretCipher(new byte[16]));
        assertThrows(IllegalArgumentException.class, () -> new SecretCipher(new byte[64]));
        assertThrows(IllegalArgumentException.class, () -> new SecretCipher(null));
    }
}
