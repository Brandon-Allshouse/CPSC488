package edu.cpsc488.brainfeed;

import edu.cpsc488.brainfeed.auth.LoginRateLimiter;
import edu.cpsc488.brainfeed.auth.SecurityLog;
import io.javalin.http.Context;

import java.time.Duration;

/**
 * A per-minute request limit for one group of endpoints (say, the feed or playlist changes),
 * counted per client IP (IPv6 by its /64, see {@link ClientIp#limitKey}) and, for signed-in
 * writes, per account too. Over the limit is a 429 with a plain message and a {@code security}
 * log line ({@link SecurityLog} mutes floods of those).
 *
 * <p>Each controller keeps one instance per group, so the counters live as long as the controller
 * and a request costs one map update per limit, with no database work.
 */
public final class RequestLimit {

    // Every group is counted per minute, so the limits in each controller read as "N a minute".
    static final Duration WINDOW = Duration.ofMinutes(1);

    private final String event;
    private final String message;
    private final LoginRateLimiter perIp;
    // null when the group is only counted per IP
    private final LoginRateLimiter perUser;

    /** Use {@link #perIp} or {@link #perIpAndUser}. A {@code userPerMinute} of 0 means no account limit. */
    private RequestLimit(String event, String message, int ipPerMinute, int userPerMinute) {
        this.event = event;
        this.message = message;
        this.perIp = new LoginRateLimiter(ipPerMinute, WINDOW);
        this.perUser = userPerMinute > 0 ? new LoginRateLimiter(userPerMinute, WINDOW) : null;
    }

    /** Counted per IP only, for reads that guests can make too. */
    public static RequestLimit perIp(String event, int perMinute, String message) {
        return new RequestLimit(event, message, perMinute, 0);
    }

    /** Counted per IP, and also per account once {@link #checkUser} knows who's asking. */
    public static RequestLimit perIpAndUser(String event, int ipPerMinute, int userPerMinute, String message) {
        return new RequestLimit(event, message, ipPerMinute, userPerMinute);
    }

    /**
     * Counts this request against its IP, or throws a 429. Call it before anything else, including
     * the session lookup, so a flood is turned away before it costs a database query. Returns the
     * key it was counted under, for {@link #checkUser}.
     */
    public String checkIp(Context ctx) {
        String ipKey = ClientIp.limitKey(ctx.ip());
        if (!perIp.tryRecord(ipKey)) {
            refuse(ctx, null);
        }
        return ipKey;
    }

    /**
     * Counts this request against the signed-in account, or throws a 429. A request the account
     * limit refuses gives its IP count back, so one person going too fast doesn't use up the
     * allowance of everyone else on their network.
     */
    public void checkUser(Context ctx, String ipKey, long userId) {
        if (perUser != null && !perUser.tryRecord(Long.toString(userId))) {
            perIp.undoLast(ipKey);
            refuse(ctx, userId);
        }
    }

    /** Logs the refusal as a security event (no user for per-IP refusals) and throws the 429. */
    private void refuse(Context ctx, Long userId) {
        SecurityLog.failure(event, ctx, userId, "too many requests");
        throw ApiException.tooManyRequests(message);
    }
}
