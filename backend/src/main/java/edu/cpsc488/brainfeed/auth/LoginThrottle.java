package edu.cpsc488.brainfeed.auth;

import edu.cpsc488.brainfeed.ClientIp;

import java.time.Duration;

/**
 * Decides when failed logins block further attempts (NIST SP 800-63B §3.2.2, OWASP Authentication
 * Cheat Sheet). Three counters, all over the same window:
 * <ul>
 *   <li><b>Per IP</b> (strict): one computer can't guess passwords for lots of accounts.</li>
 *   <li><b>Per account from one IP</b> (strict): one computer can't keep guessing one account.</li>
 *   <li><b>Per account from anywhere</b> (loose, NIST's cap of 100): stops a guessing attack spread
 *       over many IPs.</li>
 * </ul>
 * IPv6 addresses are counted by their /64 ({@link ClientIp#limitKey}), so one host can't dodge
 * the per-IP limits by switching addresses.
 *
 * <p>There used to be one strict per-account counter, which let anyone who knew your email lock you
 * out indefinitely with 10 wrong passwords every 15 minutes. Now the strict account counter only
 * blocks the IP doing the guessing; locking you out everywhere takes 100 failures, which one IP
 * can't produce (it's blocked at 10).
 */
public class LoginThrottle {

    static final int PER_IP_FAILURES = 10;
    static final int PER_ACCOUNT_FROM_IP_FAILURES = 10;
    // NIST SP 800-63B §3.2.2 caps consecutive failures per account at 100.
    static final int PER_ACCOUNT_FAILURES = 100;
    static final Duration WINDOW = Duration.ofMinutes(15);

    private final LoginRateLimiter perIp;
    private final LoginRateLimiter perAccountFromIp;
    private final LoginRateLimiter perAccount;
    private final Duration window;

    /** The limits used by the app: 10 / 10 / 100 failures per 15 minutes. */
    public LoginThrottle() {
        this(PER_IP_FAILURES, PER_ACCOUNT_FROM_IP_FAILURES, PER_ACCOUNT_FAILURES, WINDOW);
    }

    /** For tests, with small limits. */
    LoginThrottle(int perIp, int perAccountFromIp, int perAccount, Duration window) {
        this.perIp = new LoginRateLimiter(perIp, window);
        this.perAccountFromIp = new LoginRateLimiter(perAccountFromIp, window);
        this.perAccount = new LoginRateLimiter(perAccount, window);
        this.window = window;
    }

    /** How long failures are counted for, which is also how long a block lasts at most. */
    public Duration window() {
        return window;
    }

    /** True if a login for this email from this IP shouldn't even be checked right now. */
    public boolean isBlocked(String ip, String email) {
        ip = ClientIp.limitKey(ip);
        return perIp.isLimited(ip) || perAccountFromIp.isLimited(pair(ip, email)) || perAccount.isLimited(email);
    }

    /**
     * Checks the limits and counts this login as a failure in one step, before the password is
     * hashed. Checking first and counting after the hash let a burst of parallel requests all pass
     * the check before any was counted (30 at once all got a guess instead of 10). A wrong password
     * needs nothing more; follow a right one with {@link #succeeded}. If the request dies on a
     * server error the guess stays counted, which errs on the safe side.
     *
     * @return false if blocked, in which case nothing is counted
     */
    public synchronized boolean tryStart(String ip, String email) {
        if (isBlocked(ip, email)) {
            return false;
        }
        recordFailure(ip, email);
        return true;
    }

    /** The right password after {@link #tryStart}: the IP gets its count back and the account is cleared. */
    public void succeeded(String ip, String email) {
        ip = ClientIp.limitKey(ip);
        perIp.undoLast(ip);
        recordSuccess(ip, email);
    }

    /** Takes back what {@link #tryStart} counted, for a right password that still can't log in (banned). */
    public void cancel(String ip, String email) {
        ip = ClientIp.limitKey(ip);
        perIp.undoLast(ip);
        perAccountFromIp.undoLast(pair(ip, email));
        perAccount.undoLast(email);
    }

    /** A wrong password (or unknown email). */
    public void recordFailure(String ip, String email) {
        ip = ClientIp.limitKey(ip);
        perIp.record(ip);
        perAccountFromIp.record(pair(ip, email));
        perAccount.record(email);
    }

    /** Input too big to be a real login: counts against the IP only, since it can't be anyone's account. */
    public void recordJunk(String ip) {
        perIp.record(ClientIp.limitKey(ip));
    }

    /**
     * The right password clears that account's counters. The IP's count isn't cleared, so an
     * attacker can't reset their limit by logging into their own account between guesses.
     */
    public void recordSuccess(String ip, String email) {
        ip = ClientIp.limitKey(ip);
        perAccountFromIp.reset(pair(ip, email));
        perAccount.reset(email);
    }

    // IP keys never contain a space (ClientIp only returns parsed addresses), so this can't make
    // two different ip/email pairs look the same.
    private static String pair(String ip, String email) {
        return ip + " " + email;
    }
}
