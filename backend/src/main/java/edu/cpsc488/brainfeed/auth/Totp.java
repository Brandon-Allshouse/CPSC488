package edu.cpsc488.brainfeed.auth;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.OptionalLong;

/**
 * Authenticator app codes (TOTP, RFC 6238): HMAC-SHA-1, 6 digits, a new code every 30 seconds.
 * Those are the only settings Google Authenticator, Microsoft Authenticator and most other apps
 * all support, which is why it's SHA-1. SHA-1's collision weakness doesn't matter for HMAC.
 *
 * <p>This class only does the math. Stopping a code from being used twice and limiting guesses
 * happen in {@link Mfa}.
 */
final class Totp {

    static final int DIGITS = 6;
    static final long STEP_SECONDS = 30;
    // 160 bits, the size RFC 4226 recommends and HMAC-SHA-1's own block of output.
    static final int SECRET_BYTES = 20;
    // A phone's clock can be a little off, so the codes just before and after now are accepted too.
    static final int DRIFT_STEPS = 1;
    static final String ISSUER = "BrainFeed";

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final char[] BASE32 = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567".toCharArray();

    /** Static helpers only. */
    private Totp() {
    }

    /** A new random 160-bit secret from a secure generator. */
    static byte[] newSecret() {
        byte[] secret = new byte[SECRET_BYTES];
        RANDOM.nextBytes(secret);
        return secret;
    }

    /** Which 30-second step a moment falls in (RFC 6238's T). */
    static long stepAt(Instant time) {
        return Math.floorDiv(time.getEpochSecond(), STEP_SECONDS);
    }

    /** The 6-digit code for one step. */
    static String code(byte[] secret, long step) {
        return code(secret, step, DIGITS);
    }

    /** RFC 4226 HOTP with the step as the counter. The digit count is a parameter only for the RFC's 8-digit test vectors. */
    static String code(byte[] secret, long step, int digits) {
        byte[] counter = new byte[8];
        for (int i = 7; i >= 0; i--) {
            counter[i] = (byte) step;
            step >>>= 8;
        }
        byte[] hash;
        try {
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(secret, "HmacSHA1"));
            hash = mac.doFinal(counter);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
        int offset = hash[hash.length - 1] & 0x0f;
        int binary = ((hash[offset] & 0x7f) << 24)
                | ((hash[offset + 1] & 0xff) << 16)
                | ((hash[offset + 2] & 0xff) << 8)
                | (hash[offset + 3] & 0xff);
        int modulus = 1;
        for (int i = 0; i < digits; i++) {
            modulus *= 10;
        }
        String value = Integer.toString(binary % modulus);
        return "0".repeat(digits - value.length()) + value;
    }

    /**
     * The step whose code matches {@code code}, looking one step either side of {@code now}, or
     * empty if none does. Every candidate is computed and compared in constant time, so the
     * response time doesn't hint at how close a guess was or which step matched.
     */
    static OptionalLong matchingStep(byte[] secret, String code, long now) {
        byte[] given = code.getBytes(StandardCharsets.US_ASCII);
        long found = -1;
        for (long step = now - DRIFT_STEPS; step <= now + DRIFT_STEPS; step++) {
            byte[] expected = code(secret, step).getBytes(StandardCharsets.US_ASCII);
            if (MessageDigest.isEqual(expected, given) && found < 0) {
                found = step;
            }
        }
        return found < 0 ? OptionalLong.empty() : OptionalLong.of(found);
    }

    /** RFC 4648 base32 without padding, which is how authenticator apps expect the secret. */
    static String base32(byte[] data) {
        StringBuilder out = new StringBuilder((data.length * 8 + 4) / 5);
        int buffer = 0;
        int bits = 0;
        for (byte b : data) {
            buffer = (buffer << 8) | (b & 0xff);
            bits += 8;
            while (bits >= 5) {
                out.append(BASE32[(buffer >>> (bits - 5)) & 31]);
                bits -= 5;
            }
        }
        if (bits > 0) {
            out.append(BASE32[(buffer << (5 - bits)) & 31]);
        }
        return out.toString();
    }

    /**
     * The otpauth:// link the QR code holds (Google's "Key Uri Format"). The account label is the
     * email, since usernames can change; the issuer is repeated as a parameter because some apps
     * only read one of the two.
     */
    static String uri(String account, byte[] secret) {
        String label = encode(ISSUER) + ":" + encode(account);
        return "otpauth://totp/" + label + "?secret=" + base32(secret) + "&issuer=" + encode(ISSUER)
                + "&algorithm=SHA1&digits=" + DIGITS + "&period=" + STEP_SECONDS;
    }

    // URLEncoder writes spaces as "+", which otpauth labels don't understand.
    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }
}
