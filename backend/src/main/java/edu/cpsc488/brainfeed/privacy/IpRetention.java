package edu.cpsc488.brainfeed.privacy;

import edu.cpsc488.brainfeed.db.Database;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

/**
 * Clears stored IP addresses once they're older than {@link #KEEP}. IP addresses are personal data
 * (GDPR and similar laws), and admins only need recent ones to spot abuse, so keeping them forever
 * was all risk and no use. App runs this once at startup and then once a day.
 *
 * <p>Each IP is aged by the time it was written: a sign-up IP by the account's {@code created_at},
 * the last-login IP by {@code last_login_at} and an admin action's IP by its {@code created_at}.
 * The times themselves stay, so the admin page still shows when someone signed up or last logged
 * in. A last-login IP with no time (which the app never writes) is cleared, since its age is
 * unknown.
 */
public class IpRetention implements Runnable {

    private static final Logger log = LoggerFactory.getLogger(IpRetention.class);

    /** How long an IP address is kept. Long enough to look into abuse reported weeks later. */
    public static final Duration KEEP = Duration.ofDays(90);

    /** How many IPs one run cleared, per column. */
    public record Cleared(int signupIps, int lastLoginIps, int adminActionIps) {

        /** All IPs cleared in the run, for the log line. */
        int total() {
            return signupIps + lastLoginIps + adminActionIps;
        }
    }

    private final DataSource dataSource;
    private final Clock clock;

    /** Uses the real UTC clock. */
    public IpRetention(DataSource dataSource) {
        this(dataSource, Clock.systemUTC());
    }

    /** For tests, with a fixed time. */
    IpRetention(DataSource dataSource, Clock clock) {
        this.dataSource = dataSource;
        this.clock = clock;
    }

    /** The scheduled run: clears old IPs and logs how many. Never throws. */
    @Override
    public void run() {
        // Catch everything: a scheduled task that throws is quietly never run again, and a missed
        // day is simply caught up by the next run.
        try {
            Cleared cleared = clearOld();
            if (cleared.total() > 0) {
                log.info("Cleared IP addresses older than {} days: {} sign-up, {} last-login, {} admin action",
                        KEEP.toDays(), cleared.signupIps(), cleared.lastLoginIps(), cleared.adminActionIps());
            }
        } catch (RuntimeException e) {
            log.error("Couldn't clear old IP addresses; trying again tomorrow", e);
        }
    }

    /**
     * Clears every IP written before now minus {@link #KEEP}. One written exactly at that moment is
     * kept until the next run. All three in one transaction, so a failure leaves nothing half done.
     */
    public Cleared clearOld() {
        // an OffsetDateTime, so the JVM's time zone can't shift the cutoff
        OffsetDateTime cutoff = clock.instant().minus(KEEP).atOffset(ZoneOffset.UTC);
        return Database.inTransaction(dataSource, conn -> new Cleared(
                update(conn, "UPDATE users SET signup_ip = NULL WHERE signup_ip IS NOT NULL AND created_at < ?", cutoff),
                update(conn, """
                        UPDATE users SET last_login_ip = NULL
                        WHERE last_login_ip IS NOT NULL AND (last_login_at IS NULL OR last_login_at < ?)""", cutoff),
                update(conn, "UPDATE admin_actions SET ip = NULL WHERE ip IS NOT NULL AND created_at < ?", cutoff)));
    }

    /** Runs one UPDATE with the cutoff as its only parameter and returns how many rows changed. */
    private static int update(Connection conn, String sql, OffsetDateTime cutoff) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setObject(1, cutoff);
            return ps.executeUpdate();
        }
    }
}
