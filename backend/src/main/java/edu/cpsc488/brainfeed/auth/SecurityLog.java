package edu.cpsc488.brainfeed.auth;

import edu.cpsc488.brainfeed.ClientIp;
import io.javalin.http.Context;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.regex.Pattern;

/**
 * Security event log (OWASP Top 10 A09, OWASP Logging Cheat Sheet). Records who did what, from
 * where, and whether it worked, without passwords, session tokens or email addresses. All values
 * are stripped of control characters so user input can't forge fake log lines.
 */
public final class SecurityLog {

    private static final Logger log = LoggerFactory.getLogger("security");

    // Where events are also saved so admins can read them (see SecurityLogFile). Set once at
    // startup by App; null in tests, where events only go to the console.
    private static volatile SecurityLogFile file;

    // The file keeps about 10 MB by default, so one IP repeating a refused request (cross-site POSTs, blocked
    // logins) could push every older line out within a minute, including the evidence of its own
    // attack. Past this many of the same failure per IP a minute, the rest aren't written.
    static final int REPEATS_PER_MINUTE = 60;
    private static final Duration REPEAT_WINDOW = Duration.ofMinutes(1);
    private static volatile LoginRateLimiter repeats = newRepeatLimiter();

    // \p{Cc} is every control character, not only the ASCII ones \p{Cntrl} covers: a header can
    // carry U+0085 (NEL), which some log viewers start a new line on, and so do U+2028 and U+2029.
    // \p{Cf} is the invisible format characters, like the right-to-left override U+202E, which can
    // make a line on the admin page read differently from what was logged.
    private static final Pattern UNSAFE = Pattern.compile("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}\"]");
    // SecurityLogFile sizes its reads from this, so keep them in step.
    static final int MAX_FIELD = 200;
    // What an unknown value (no user, no IP) is written as.
    static final String MISSING = "-";

    /** Static helpers only. */
    private SecurityLog() {
    }

    /** Also saves every event to this file from now on. Called once by App at startup. */
    public static void writeTo(SecurityLogFile logFile) {
        file = logFile;
        // a new file starts with fresh counts (tests swap files between runs)
        repeats = newRepeatLimiter();
    }

    /** Counts each failure event per IP, to mute floods (see {@link #REPEATS_PER_MINUTE}). */
    private static LoginRateLimiter newRepeatLimiter() {
        return new LoginRateLimiter(REPEATS_PER_MINUTE, REPEAT_WINDOW);
    }

    /** Logs an action that worked. {@code userId} is null when nobody is logged in. */
    public static void success(String event, Context ctx, Long userId) {
        log.info("event={} outcome=success user={} ip={} ua=\"{}\"",
                event, userId == null ? MISSING : userId, clean(ctx.ip()), clean(ctx.userAgent()));
        saveToFile(event, "success", userId, ctx, null);
    }

    /** Same, plus what the action was done to (e.g. which user an admin banned). */
    public static void success(String event, Context ctx, Long userId, String detail) {
        log.info("event={} outcome=success user={} ip={} detail=\"{}\" ua=\"{}\"",
                event, userId == null ? MISSING : userId, clean(ctx.ip()), clean(detail), clean(ctx.userAgent()));
        saveToFile(event, "success", userId, ctx, detail);
    }

    /** Logs a refused or failed action, with a short reason (never a password or email). */
    public static void failure(String event, Context ctx, Long userId, String reason) {
        LoginRateLimiter limiter = repeats;
        String key = event + " " + ClientIp.limitKey(ctx.ip());
        if (!limiter.tryRecord(key)) {
            return;
        }
        if (limiter.isLimited(key)) {
            // in front, since clean() cuts long reasons (like a blocked Origin) at 200 characters
            reason = "repeats muted for a minute: " + reason;
        }
        log.warn("event={} outcome=failure user={} ip={} reason=\"{}\" ua=\"{}\"",
                event, userId == null ? MISSING : userId, clean(ctx.ip()), clean(reason), clean(ctx.userAgent()));
        saveToFile(event, "failure", userId, ctx, reason);
    }

    /** Also appends the event to the security log file, if App set one up. Text fields are cleaned first. */
    private static void saveToFile(String event, String outcome, Long userId, Context ctx, String detail) {
        SecurityLogFile logFile = file;
        if (logFile != null) {
            logFile.append(clean(event), outcome, userId == null ? MISSING : userId.toString(), clean(ctx.ip()), clean(detail));
        }
    }

    /**
     * Makes a value safe to log: control, format and line-separator characters and double quotes
     * become "_", and it's cut to 200 characters. Null becomes "-".
     */
    static String clean(String value) {
        if (value == null) {
            return MISSING;
        }
        String cleaned = UNSAFE.matcher(value).replaceAll("_");
        if (cleaned.length() <= MAX_FIELD) {
            return cleaned;
        }
        // don't leave half an emoji at the end
        int end = Character.isHighSurrogate(cleaned.charAt(MAX_FIELD - 1)) ? MAX_FIELD - 1 : MAX_FIELD;
        return cleaned.substring(0, end);
    }
}
