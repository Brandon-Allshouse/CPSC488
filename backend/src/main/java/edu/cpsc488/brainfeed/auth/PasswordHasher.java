package edu.cpsc488.brainfeed.auth;

import edu.cpsc488.brainfeed.ApiException;
import org.bouncycastle.crypto.generators.Argon2BytesGenerator;
import org.bouncycastle.crypto.params.Argon2Parameters;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.text.Normalizer;
import java.time.Duration;
import java.util.Arrays;
import java.util.Base64;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * Password hashing per the OWASP Password Storage Cheat Sheet and NIST SP 800-63B §3.1.1.2:
 * <ul>
 *   <li>Argon2id (OWASP's first choice) with m=19 MiB, t=2, p=1 (OWASP's recommended minimum).</li>
 *   <li>A unique 128-bit random salt per password, stored in the hash string.</li>
 *   <li>A secret pepper (HMAC-SHA256 key) kept outside the database, so a stolen database alone
 *       can't be brute-forced.</li>
 *   <li>Unicode NFKC normalization, so the same password typed on different devices matches.</li>
 * </ul>
 * Hashes are stored in the standard PHC string format: {@code $argon2id$v=19$m=..,t=..,p=..$salt$hash}.
 */
public final class PasswordHasher {

    // Cost settings for new hashes. Each stored hash records the settings it was made with, so
    // raising these later is safe: old hashes still verify. They just won't be upgraded
    // automatically; that would mean re-hashing at the next successful login.
    static final int MEMORY_KB = 19_456;
    static final int ITERATIONS = 2;
    static final int PARALLELISM = 1;
    private static final int SALT_BYTES = 16;
    private static final int HASH_BYTES = 32;

    /** Shortest PASSWORD_PEPPER accepted: 256 bits, the HMAC-SHA-256 key size. */
    public static final int MIN_PEPPER_BYTES = 32;
    // How long a login waits for a hashing slot before getting a 503 instead.
    static final Duration PERMIT_WAIT = Duration.ofSeconds(10);
    private static final String BUSY = "The server is busy. Please try again in a moment.";

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Base64.Encoder B64_ENCODE = Base64.getEncoder().withoutPadding();
    private static final Base64.Decoder B64_DECODE = Base64.getDecoder();

    private final byte[] pepper;
    // Each hash uses ~19 MiB of memory; cap concurrent hashes so a login flood can't exhaust RAM.
    private final Semaphore permits;

    /**
     * @param pepper              PASSWORD_PEPPER from .env, at least 32 bytes; mixed into every hash
     *                            so a stolen database alone can't be cracked
     * @param maxConcurrentHashes how many hashes may run at once (each needs ~19 MiB of memory)
     */
    public PasswordHasher(byte[] pepper, int maxConcurrentHashes) {
        if (pepper == null || pepper.length < MIN_PEPPER_BYTES) {
            throw new IllegalArgumentException("Password pepper must be at least " + MIN_PEPPER_BYTES + " bytes.");
        }
        this.pepper = pepper.clone();
        this.permits = new Semaphore(maxConcurrentHashes, true);
    }

    /** Hashes a new password with a fresh salt. Returns the PHC string to store. */
    public String hash(String password) {
        byte[] salt = new byte[SALT_BYTES];
        RANDOM.nextBytes(salt);
        byte[] hash = argon2(password, salt, MEMORY_KB, ITERATIONS, PARALLELISM, HASH_BYTES);
        return "$argon2id$v=19$m=" + MEMORY_KB + ",t=" + ITERATIONS + ",p=" + PARALLELISM
                + "$" + B64_ENCODE.encodeToString(salt) + "$" + B64_ENCODE.encodeToString(hash);
    }

    /** True if {@code password} matches the stored hash. A malformed hash just doesn't match. */
    public boolean verify(String password, String encoded) {
        // ["", "argon2id", "v=19", "m=..,t=..,p=..", salt, hash]
        String[] parts = encoded == null ? new String[0] : encoded.split("\\$");
        if (parts.length != 6 || !parts[1].equals("argon2id") || !parts[2].equals("v=19")) {
            return false;
        }
        try {
            int memory = 0, iterations = 0, parallelism = 0;
            for (String param : parts[3].split(",")) {
                String[] kv = param.split("=", 2);
                int value = Integer.parseInt(kv[1]);
                switch (kv[0]) {
                    case "m" -> memory = value;
                    case "t" -> iterations = value;
                    case "p" -> parallelism = value;
                    default -> {
                        return false;
                    }
                }
            }
            byte[] salt = B64_DECODE.decode(parts[4]);
            byte[] expected = B64_DECODE.decode(parts[5]);
            byte[] actual = argon2(password, salt, memory, iterations, parallelism, expected.length);
            // Constant-time comparison so response timing doesn't leak how many bytes matched.
            return MessageDigest.isEqual(expected, actual);
        } catch (IllegalArgumentException | ArrayIndexOutOfBoundsException e) {
            return false;
        }
    }

    /** NFKC normalization per NIST SP 800-63B; also used by the password policy for length checks. */
    static String normalize(String password) {
        return Normalizer.normalize(password, Normalizer.Form.NFKC);
    }

    /**
     * Argon2id of the peppered, NFKC-normalized password. Waits for a permit first, so only a few
     * hashes use memory at once, and wipes the peppered input afterwards.
     */
    private byte[] argon2(String password, byte[] salt, int memoryKb, int iterations, int parallelism, int length) {
        byte[] input = pepper(normalize(password).getBytes(StandardCharsets.UTF_8));
        Argon2Parameters params = new Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
                .withVersion(Argon2Parameters.ARGON2_VERSION_13)
                .withMemoryAsKB(memoryKb)
                .withIterations(iterations)
                .withParallelism(parallelism)
                .withSalt(salt)
                .build();
        byte[] out = new byte[length];

        acquire();
        try {
            Argon2BytesGenerator generator = new Argon2BytesGenerator();
            generator.init(params);
            generator.generateBytes(input, out);
            return out;
        } finally {
            permits.release();
            Arrays.fill(input, (byte) 0);
        }
    }

    /**
     * HMAC-SHA-256 of the password with the pepper as key, which also turns a password of any length
     * into 32 bytes. Wipes the input bytes when done.
     */
    private byte[] pepper(byte[] normalizedPassword) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(pepper, "HmacSHA256"));
            return mac.doFinal(normalizedPassword);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        } finally {
            Arrays.fill(normalizedPassword, (byte) 0);
        }
    }

    /**
     * Waits up to {@link #PERMIT_WAIT} for a hashing permit. Under a flood the caller gets a 503
     * instead of queueing forever and holding a request thread.
     */
    private void acquire() {
        try {
            if (!permits.tryAcquire(PERMIT_WAIT.toMillis(), TimeUnit.MILLISECONDS)) {
                throw new ApiException(503, BUSY);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ApiException(503, BUSY);
        }
    }
}
