package edu.cpsc488.brainfeed.auth;

import edu.cpsc488.brainfeed.ApiException;
import edu.cpsc488.brainfeed.ClientIp;
import io.javalin.http.Context;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.regex.Pattern;

/**
 * Two-step verification: a code from an authenticator app (TOTP) or a one-time recovery code,
 * asked for after the password (NIST SP 800-63B rev. 4 §3.1.4 and §3.1.2, OWASP ASVS 4.0 V2.6
 * and V2.8). {@link AuthController} uses it for the login step and {@link MfaController} for the
 * Account page.
 *
 * <p>Security-sensitive: read SECURITY.md ("Two-step verification") before changing anything.
 */
public class Mfa {

    private static final Logger log = LoggerFactory.getLogger(Mfa.class);

    /** How long the browser has to enter the code after a right password. */
    static final Duration PENDING_LOGIN = Duration.ofMinutes(5);
    /** Size of MFA_ENCRYPTION_KEY: exactly 32 bytes, an AES-256 key. */
    public static final int KEY_BYTES = SecretCipher.KEY_BYTES;
    /** Wrong codes allowed on one pending login before the password is needed again. */
    static final int PENDING_LOGIN_ATTEMPTS = 5;

    private static final Pattern SIX_DIGITS = Pattern.compile("^[0-9]{6}$");
    private static final Pattern SPACES = Pattern.compile("\\s");

    /** What a code turned out to be. */
    enum CodeCheck { APP_CODE, RECOVERY_CODE, WRONG }

    /** What the Account page shows to set up the app. */
    record Setup(String secret, String uri, List<String> qr) {
    }

    private final MfaRepository repository;
    private final SecretCipher cipher;
    private final RecoveryCodes recoveryCodes;
    private final Clock clock;

    // A 6-digit code is right by chance 3 times in a million guesses (three steps are accepted),
    // so guesses are limited hard: 10 per account per 15 minutes and 100 a day, plus 20 per IP per
    // 15 minutes. Getting this far needs the right password, so the strict per-account limits can
    // only be used against an account by someone who already knows its password. A day of maximum
    // guessing has about a 1 in 3,000 chance (NIST SP 800-63B §3.2.2 caps failures at 100).
    static final Duration SHORT_WINDOW = Duration.ofMinutes(15);
    static final int PER_ACCOUNT_CODES = 10;
    static final int PER_ACCOUNT_DAILY_CODES = 100;
    static final int PER_IP_CODES = 20;
    // Anything longer can't be an app code or a recovery code, so it isn't looked at.
    static final int MAX_CODE_INPUT = RecoveryCodes.MAX_INPUT;

    private final LoginRateLimiter perAccount = new LoginRateLimiter(PER_ACCOUNT_CODES, SHORT_WINDOW);
    private final LoginRateLimiter perAccountDaily = new LoginRateLimiter(PER_ACCOUNT_DAILY_CODES, Duration.ofDays(1));
    private final LoginRateLimiter perIp = new LoginRateLimiter(PER_IP_CODES, SHORT_WINDOW);

    /**
     * @param encryptionKey MFA_ENCRYPTION_KEY, exactly 32 bytes
     * @param pepper        PASSWORD_PEPPER; recovery codes are hashed with a key made from it
     */
    public Mfa(MfaRepository repository, byte[] encryptionKey, byte[] pepper) {
        this(repository, encryptionKey, pepper, Clock.systemUTC());
    }

    /** For tests, with a clock they control. */
    Mfa(MfaRepository repository, byte[] encryptionKey, byte[] pepper, Clock clock) {
        this.repository = repository;
        this.cipher = new SecretCipher(encryptionKey);
        this.recoveryCodes = new RecoveryCodes(pepper);
        this.clock = clock;
    }

    /** Whether two-step verification is on (setup confirmed, not just started). */
    boolean isEnabled(long userId) {
        return repository.isEnabled(userId);
    }

    /** How many unused recovery codes the user has, for the Account page. */
    int recoveryCodesLeft(long userId) {
        return repository.recoveryCodesLeft(userId);
    }

    /**
     * A new secret for the user to scan. It doesn't count until confirmed with a code
     * ({@link #confirmSetup}), so a half-finished setup can't lock anyone out.
     *
     * @return empty if two-step verification is already on
     */
    Optional<Setup> startSetup(User user) {
        byte[] secret = Totp.newSecret();
        if (!repository.savePendingSecret(user.id(), cipher.encrypt(secret, user.id()))) {
            return Optional.empty();
        }
        String uri = Totp.uri(user.email(), secret);
        return Optional.of(new Setup(Totp.base32(secret), uri, QrCodes.rows(uri)));
    }

    /**
     * Turns two-step verification on once the user proves the app works, and returns the new
     * recovery codes (shown once, only their hashes are kept). Empty if the code was wrong.
     */
    Optional<List<String>> confirmSetup(Context ctx, User user, String code) {
        String digits = requireCode(code);
        limit(ctx, user.id(), "mfa_enable");
        Optional<MfaRepository.Secret> stored = repository.findSecret(user.id());
        if (stored.isEmpty() || stored.get().enabled()) {
            undo(ctx, user.id());
            throw ApiException.conflict("Start setup again to get a new QR code.");
        }
        OptionalLong step = SIX_DIGITS.matcher(digits).matches()
                ? matchingStep(stored.get(), user.id(), digits)
                : OptionalLong.empty();
        List<String> codes = RecoveryCodes.generate();
        if (step.isEmpty() || !repository.enable(user.id(), stored.get().encrypted(), step.getAsLong(), hashes(codes))) {
            SecurityLog.failure("mfa_enable", ctx, user.id(), "wrong code");
            return Optional.empty();
        }
        succeeded(ctx, user.id());
        return Optional.of(codes);
    }

    /**
     * Checks an app code or a recovery code for a user with two-step verification on. Limited
     * per account and IP (429 when over). A wrong or reused code is logged under {@code event}.
     */
    CodeCheck checkCode(Context ctx, long userId, String code, String event) {
        String typed = requireCode(code);
        limit(ctx, userId, event);

        CodeCheck result = CodeCheck.WRONG;
        String reason = "wrong code";
        if (SIX_DIGITS.matcher(typed).matches()) {
            Optional<MfaRepository.Secret> stored = repository.findSecret(userId);
            if (stored.isPresent() && stored.get().enabled()) {
                OptionalLong step = matchingStep(stored.get(), userId, typed);
                if (step.isPresent()) {
                    if (repository.claimStep(userId, step.getAsLong(), true)) {
                        result = CodeCheck.APP_CODE;
                    } else {
                        // A right code that was already used: someone may have watched it being
                        // typed, or the request was replayed (OWASP ASVS 2.8.5 says to log it).
                        reason = "code reused";
                    }
                }
            }
        } else {
            Optional<String> recovery = RecoveryCodes.normalize(typed);
            if (recovery.isPresent() && repository.useRecoveryCode(userId, recoveryCodes.hash(recovery.get()))) {
                result = CodeCheck.RECOVERY_CODE;
            }
        }

        if (result == CodeCheck.WRONG) {
            SecurityLog.failure(event, ctx, userId, reason);
        } else {
            succeeded(ctx, userId);
            if (result == CodeCheck.RECOVERY_CODE) {
                // never the code itself
                SecurityLog.success("mfa_recovery_code_used", ctx, userId,
                        repository.recoveryCodesLeft(userId) + " left");
            }
        }
        return result;
    }

    /**
     * A new set of recovery codes; the old ones stop working. The caller checks password and code
     * first. Empty if two-step verification was turned off in the meantime.
     */
    Optional<List<String>> regenerateRecoveryCodes(long userId) {
        List<String> codes = RecoveryCodes.generate();
        return repository.replaceRecoveryCodes(userId, hashes(codes)) ? Optional.of(codes) : Optional.empty();
    }

    /** Turns it off. The caller checks password and code first (MfaController). */
    void disable(long userId) {
        repository.disable(userId);
    }

    // --- The login step ---

    /** Starts the code step after a right password. Returns the token for the cookie. */
    String startLogin(long userId) {
        repository.deleteExpiredPendingLogins();
        return repository.createPendingLogin(userId, PENDING_LOGIN);
    }

    /** Whose pending login this cookie token is, or empty if it's unknown or expired. */
    Optional<Long> pendingLoginUser(String token) {
        return repository.findPendingLogin(token).map(MfaRepository.PendingLogin::userId);
    }

    /** Single use: true for exactly one caller. */
    boolean finishLogin(String token) {
        return repository.consumePendingLogin(token);
    }

    /** A wrong code on a pending login. False once it has used up its attempts and is gone. */
    boolean failLogin(String token) {
        return repository.failPendingLogin(token, PENDING_LOGIN_ATTEMPTS);
    }

    /** Ends a pending login early, e.g. when the account was banned or deleted meanwhile. */
    void cancelLogin(String token) {
        repository.deletePendingLogin(token);
    }

    // --- Helpers ---

    /** The current 30-second TOTP step, from the injectable clock. */
    private long now() {
        return Totp.stepAt(clock.instant());
    }

    /**
     * The step a 6-digit code matches, if any. A secret that won't decrypt (MFA_ENCRYPTION_KEY was
     * changed, or the row was tampered with) counts as a wrong code rather than a 500, so the
     * user can still get in with a recovery code and set the app up again.
     */
    private OptionalLong matchingStep(MfaRepository.Secret stored, long userId, String code) {
        byte[] secret;
        try {
            secret = cipher.decrypt(stored.encrypted(), userId);
        } catch (IllegalStateException e) {
            log.error("Two-step secret of user {} can't be decrypted: {}", userId, e.getMessage());
            return OptionalLong.empty();
        }
        return Totp.matchingStep(secret, code, now());
    }

    /** The stored form of each recovery code; the codes themselves are never saved. */
    private List<String> hashes(List<String> codes) {
        List<String> hashes = new ArrayList<>(codes.size());
        for (String code : codes) {
            hashes.add(recoveryCodes.hash(code));
        }
        return hashes;
    }

    // Spaces are dropped because apps show codes as "123 456". Anything long can't be either kind.
    private static String requireCode(String code) {
        String typed = code == null ? "" : SPACES.matcher(code).replaceAll("");
        if (typed.isEmpty()) {
            throw ApiException.badRequest("Enter the code from your authenticator app.");
        }
        if (typed.length() > MAX_CODE_INPUT) {
            throw ApiException.badRequest("That doesn't look like a code.");
        }
        return typed;
    }

    /** Checks and counts the attempt in one step (tryRecord), so a burst can't overshoot. */
    private void limit(Context ctx, long userId, String event) {
        String ip = ipKey(ctx);
        String account = accountKey(userId);
        String waitShort = "Please wait " + SHORT_WINDOW.toMinutes() + " minutes and try again.";
        if (!perIp.tryRecord(ip)) {
            throw tooMany(ctx, userId, event, waitShort);
        }
        if (!perAccount.tryRecord(account)) {
            perIp.undoLast(ip);
            throw tooMany(ctx, userId, event, waitShort);
        }
        if (!perAccountDaily.tryRecord(account)) {
            perIp.undoLast(ip);
            perAccount.undoLast(account);
            throw tooMany(ctx, userId, event, "Please try again tomorrow.");
        }
    }

    /** Gives back an attempt that never got to check a code. */
    private void undo(Context ctx, long userId) {
        perIp.undoLast(ipKey(ctx));
        perAccount.undoLast(accountKey(userId));
        perAccountDaily.undoLast(accountKey(userId));
    }

    /**
     * A right code gives the IP its attempt back and clears the account's short-term count, so
     * people who mistype now and then are never locked out. The day's earlier wrong codes stay
     * counted, so someone guessing can't get a fresh daily allowance each time the owner logs in.
     */
    private void succeeded(Context ctx, long userId) {
        perIp.undoLast(ipKey(ctx));
        perAccount.reset(accountKey(userId));
        perAccountDaily.undoLast(accountKey(userId));
    }

    /** The 429 for too many codes, logged as a security event. Returned so callers can {@code throw} it. */
    private ApiException tooMany(Context ctx, long userId, String event, String when) {
        SecurityLog.failure(event, ctx, userId, "rate limited");
        return ApiException.tooManyRequests("Too many codes tried. " + when);
    }

    /** Rate limit key for the caller's IP (IPv6 by its /64). */
    private static String ipKey(Context ctx) {
        return "ip:" + ClientIp.limitKey(ctx.ip());
    }

    /** Rate limit key for the account. */
    private static String accountKey(long userId) {
        return "user:" + userId;
    }
}
