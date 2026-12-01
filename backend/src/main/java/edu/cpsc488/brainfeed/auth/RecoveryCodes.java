package edu.cpsc488.brainfeed.auth;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * One-time recovery codes for when the phone with the authenticator app is lost. We don't send
 * email, so these are the only way back in (SECURITY.md gap 2).
 *
 * <p>Each code is 24 random base32 characters (120 bits), shown as six groups of four. They're
 * stored as HMAC-SHA-256 with a key derived from the password pepper, not with Argon2 like
 * passwords: a password is short and chosen by a person, so it needs a slow hash to survive
 * guessing, but 120 random bits can't be guessed however fast the hash is (NIST SP 800-63B
 * §3.1.2.2 and OWASP ASVS 2.6.2 allow a plain approved hash from 112 bits up). The keyed hash
 * also means a stolen database alone can't even be checked against guesses.
 */
final class RecoveryCodes {

    static final int COUNT = 10;
    static final int LENGTH = 24;
    private static final char[] ALPHABET = "abcdefghijklmnopqrstuvwxyz234567".toCharArray();
    private static final Pattern NORMALIZED = Pattern.compile("^[a-z2-7]{" + LENGTH + "}$");
    // Spaces and dashes are how the codes are shown, so people may type them either way.
    private static final Pattern SEPARATORS = Pattern.compile("[\\s-]");
    private static final SecureRandom RANDOM = new SecureRandom();

    private final byte[] key;

    /** @param pepper PASSWORD_PEPPER, at least 32 bytes; the HMAC key is derived from it */
    RecoveryCodes(byte[] pepper) {
        if (pepper == null || pepper.length < 32) {
            throw new IllegalArgumentException("The pepper must be at least 32 bytes.");
        }
        // A key of its own, so a recovery code hash can never equal any other HMAC made with the pepper.
        this.key = hmac(pepper, "brainfeed recovery codes v1".getBytes(StandardCharsets.US_ASCII));
    }

    /** A fresh set of codes, formatted for showing: "abcd-efgh-ijkl-mnop-qrst-uvwx". */
    static List<String> generate() {
        List<String> codes = new ArrayList<>(COUNT);
        for (int i = 0; i < COUNT; i++) {
            StringBuilder code = new StringBuilder(LENGTH + 5);
            for (int c = 0; c < LENGTH; c++) {
                if (c > 0 && c % 4 == 0) {
                    code.append('-');
                }
                code.append(ALPHABET[RANDOM.nextInt(ALPHABET.length)]);
            }
            codes.add(code.toString());
        }
        return codes;
    }

    /** The code without separators and in lowercase, or empty if it can't be a recovery code. */
    static Optional<String> normalize(String input) {
        if (input == null || input.length() > 64) {
            return Optional.empty();
        }
        String code = SEPARATORS.matcher(input).replaceAll("").toLowerCase(Locale.ROOT);
        return NORMALIZED.matcher(code).matches() ? Optional.of(code) : Optional.empty();
    }

    /** What's stored for a code: hex HMAC-SHA-256. Takes a shown or typed code. */
    String hash(String code) {
        String normalized = normalize(code)
                .orElseThrow(() -> new IllegalArgumentException("Not a recovery code."));
        return HexFormat.of().formatHex(hmac(key, normalized.getBytes(StandardCharsets.US_ASCII)));
    }

    /** HMAC-SHA-256 of {@code data} under {@code key}. */
    private static byte[] hmac(byte[] key, byte[] data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(data);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
