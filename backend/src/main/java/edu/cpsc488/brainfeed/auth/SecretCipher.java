package edu.cpsc488.brainfeed.auth;

import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;

/**
 * Encrypts each user's authenticator secret before it goes in the database (AES-256-GCM, key from
 * MFA_ENCRYPTION_KEY). Unlike a password, the server needs the secret itself back to check codes,
 * so it can't be hashed; encrypting it means a stolen database or backup alone doesn't let anyone
 * make codes. The key is never stored in the database.
 *
 * <p>Stored layout: a version byte, the 12-byte random nonce, then the ciphertext with GCM's
 * 16-byte tag. A fresh nonce every time, since reusing one with the same key breaks GCM.
 */
final class SecretCipher {

    static final int KEY_BYTES = 32;
    private static final byte VERSION = 1;
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    // Fixed label in front of the user id in the associated data (8 bytes, like the id).
    private static final byte[] AAD_LABEL = "bf-totp\0".getBytes(StandardCharsets.US_ASCII);
    private static final SecureRandom RANDOM = new SecureRandom();

    private final SecretKeySpec key;

    /** @param key MFA_ENCRYPTION_KEY, exactly 32 bytes (AES-256) */
    SecretCipher(byte[] key) {
        if (key == null || key.length != KEY_BYTES) {
            throw new IllegalArgumentException("The MFA encryption key must be exactly 32 bytes.");
        }
        this.key = new SecretKeySpec(key.clone(), "AES");
    }

    /** Stored size for a secret of {@code plainLength} bytes. */
    static int storedLength(int plainLength) {
        return 1 + NONCE_BYTES + plainLength + TAG_BITS / 8;
    }

    /**
     * The user id goes in as associated data, so a ciphertext copied onto another user's row
     * won't decrypt there (someone with write access to the database can't swap in their own
     * secret for a victim's).
     */
    byte[] encrypt(byte[] plain, long userId) {
        byte[] nonce = new byte[NONCE_BYTES];
        RANDOM.nextBytes(nonce);
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, nonce));
            cipher.updateAAD(associatedData(userId));
            byte[] sealed = cipher.doFinal(plain);
            return ByteBuffer.allocate(1 + NONCE_BYTES + sealed.length)
                    .put(VERSION).put(nonce).put(sealed).array();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** @throws IllegalStateException if the data was changed, belongs to another user or used another key */
    byte[] decrypt(byte[] stored, long userId) {
        if (stored == null || stored.length < 1 + NONCE_BYTES + TAG_BITS / 8 || stored[0] != VERSION) {
            throw new IllegalStateException("Stored MFA secret has the wrong format.");
        }
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, stored, 1, NONCE_BYTES));
            cipher.updateAAD(associatedData(userId));
            return cipher.doFinal(stored, 1 + NONCE_BYTES, stored.length - 1 - NONCE_BYTES);
        } catch (AEADBadTagException e) {
            throw new IllegalStateException("Stored MFA secret failed its integrity check.");
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Ties a ciphertext to one user: a fixed label plus the user id, authenticated but not encrypted. */
    private static byte[] associatedData(long userId) {
        return ByteBuffer.allocate(AAD_LABEL.length + Long.BYTES).put(AAD_LABEL)
                .putLong(userId).array();
    }
}
