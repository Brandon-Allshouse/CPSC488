package edu.cpsc488.brainfeed.auth;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Optional;
import java.util.function.Predicate;

/**
 * Checks new passwords against the Have I Been Pwned breach corpus (NIST SP 800-63B blocklist
 * requirement) using its k-anonymity API: only the first 5 hex characters of the password's SHA-1
 * are sent, so neither the password nor its full hash ever leaves the server.
 *
 * <p>If the service is unreachable the check is skipped (fails open) and a warning is logged, so an
 * outage doesn't block sign-ups. The other policy rules still apply.
 */
public class BreachedPasswordChecker implements Predicate<String> {

    private static final Logger log = LoggerFactory.getLogger(BreachedPasswordChecker.class);
    private static final String RANGE_URL = "https://api.pwnedpasswords.com/range/";
    // The range API takes the first 5 hex characters of the SHA-1 (k-anonymity).
    static final int PREFIX_LENGTH = 5;
    // Short, so a slow or down service delays a sign-up by seconds at most before failing open.
    static final Duration TIMEOUT = Duration.ofSeconds(3);
    private static final String USER_AGENT = "brainfeed-backend";
    // A padded reply is 800-1,000 lines of about 40 bytes; anything far bigger is broken.
    static final int MAX_REPLY_BYTES = 1_000_000;

    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(TIMEOUT)
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    /** True if the password is in the breach corpus. False if it isn't, or if the check couldn't run. */
    @Override
    public boolean test(String password) {
        String sha1 = sha1Hex(PasswordHasher.normalize(password));
        String prefix = sha1.substring(0, PREFIX_LENGTH);
        String suffix = sha1.substring(PREFIX_LENGTH);

        HttpRequest request = HttpRequest.newBuilder(URI.create(RANGE_URL + prefix))
                .timeout(TIMEOUT)
                // Padding hides how many real matches the prefix has from anyone watching traffic.
                .header("Add-Padding", "true")
                .header("User-Agent", USER_AGENT)
                .GET()
                .build();
        try {
            HttpResponse<InputStream> response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
            // try-with-resources hands the connection back even when we stop reading early.
            try (InputStream body = response.body()) {
                if (response.statusCode() != 200) {
                    log.warn("Breached-password check skipped: HTTP {}", response.statusCode());
                    return false;
                }
                Optional<String> text = readCapped(body, MAX_REPLY_BYTES);
                if (text.isEmpty()) {
                    log.warn("Breached-password check skipped: reply over {} bytes", MAX_REPLY_BYTES);
                    return false;
                }
                return foundInRange(text.get(), suffix);
            }
        } catch (IOException | NumberFormatException e) {
            log.warn("Breached-password check skipped: {}", e.toString());
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /**
     * The stream as UTF-8 text, or empty if it's longer than {@code maxBytes}. Reads at most one
     * byte past the cap, so a broken or hostile reply can't fill the memory.
     */
    static Optional<String> readCapped(InputStream in, int maxBytes) throws IOException {
        byte[] bytes = in.readNBytes(maxBytes + 1);
        return bytes.length > maxBytes ? Optional.empty() : Optional.of(new String(bytes, StandardCharsets.UTF_8));
    }

    /**
     * Looks for our hash suffix in a range response. Each line is "SUFFIX:COUNT", and padding
     * lines have a count of 0, so they don't count as a match.
     */
    static boolean foundInRange(String body, String suffix) {
        for (String line : body.split("\r?\n")) {
            String[] parts = line.split(":");
            if (parts.length == 2 && parts[0].equalsIgnoreCase(suffix)) {
                return Long.parseLong(parts[1].trim()) > 0;
            }
        }
        return false;
    }

    /** Uppercase hex SHA-1, the format the Pwned Passwords range API uses. */
    static String sha1Hex(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-1").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().withUpperCase().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
