package edu.cpsc488.brainfeed.privacy;

import edu.cpsc488.brainfeed.db.TestDatabase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

// The 90-day limit on stored IP addresses, against the real database with a fixed "now", so the
// boundaries are exact: one second past 90 days is cleared, exactly 90 days is kept until the next run.
class IpRetentionTest {

    static final Instant NOW = Instant.parse("2026-12-01T12:00:00Z");
    static final Instant CUTOFF = NOW.minus(IpRetention.KEEP);

    IpRetention retention;

    @BeforeEach
    void setUp() {
        TestDatabase.reset();
        retention = new IpRetention(TestDatabase.get(), Clock.fixed(NOW, ZoneOffset.UTC));
    }

    static OffsetDateTime at(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }

    /** A user who signed up from 192.0.2.1 at {@code signedUp} and last logged in from 192.0.2.2 at {@code lastLogin}. */
    static long user(String username, Instant signedUp, Instant lastLogin) {
        long id = TestDatabase.addUser(username);
        TestDatabase.exec("""
                UPDATE users SET created_at = ?, signup_ip = '192.0.2.1', last_login_ip = '2001:db8::2', last_login_at = ?
                WHERE id = ?""", at(signedUp), lastLogin == null ? null : at(lastLogin), id);
        return id;
    }

    static long adminAction(long adminId, Instant when) {
        return TestDatabase.number("""
                INSERT INTO admin_actions (admin_id, action, target, reason, created_at, ip)
                VALUES (?, 'ban_video', 'video000001', 'spam', ?, '198.51.100.7') RETURNING id""", adminId, at(when));
    }

    static String signupIp(long id) {
        return TestDatabase.text("SELECT host(signup_ip) FROM users WHERE id = ?", id);
    }

    static String lastLoginIp(long id) {
        return TestDatabase.text("SELECT host(last_login_ip) FROM users WHERE id = ?", id);
    }

    static String actionIp(long id) {
        return TestDatabase.text("SELECT host(ip) FROM admin_actions WHERE id = ?", id);
    }

    @Test
    void ipsOlderThan90DaysAreClearedAndNewerOnesKept() {
        long old = user("testuser", CUTOFF.minusSeconds(1), CUTOFF.minusSeconds(1));
        long exact = user("testuser2", CUTOFF, CUTOFF);
        long recent = user("testuser3", CUTOFF.plusSeconds(1), NOW);

        IpRetention.Cleared cleared = retention.clearOld();

        assertEquals(new IpRetention.Cleared(1, 1, 0), cleared);
        assertNull(signupIp(old));
        assertNull(lastLoginIp(old));
        assertEquals("192.0.2.1", signupIp(exact));
        assertEquals("2001:db8::2", lastLoginIp(exact));
        assertEquals("192.0.2.1", signupIp(recent));
        assertEquals("2001:db8::2", lastLoginIp(recent));
    }

    @Test
    void eachIpIsAgedByItsOwnTime() {
        // signed up long ago, but logged in yesterday: only the sign-up IP is old
        long regular = user("testuser", NOW.minus(Duration.ofDays(400)), NOW.minus(Duration.ofDays(1)));
        retention.clearOld();
        assertNull(signupIp(regular));
        assertEquals("2001:db8::2", lastLoginIp(regular));
    }

    @Test
    void theTimesThemselvesAreKept() {
        Instant signedUp = NOW.minus(Duration.ofDays(200));
        Instant lastLogin = NOW.minus(Duration.ofDays(100));
        long id = user("testuser", signedUp, lastLogin);
        retention.clearOld();
        assertEquals(signedUp.getEpochSecond(), TestDatabase.number("SELECT extract(epoch FROM created_at)::bigint FROM users WHERE id = ?", id));
        assertEquals(lastLogin.getEpochSecond(), TestDatabase.number("SELECT extract(epoch FROM last_login_at)::bigint FROM users WHERE id = ?", id));
    }

    @Test
    void aLastLoginIpWithNoTimeIsCleared() {
        long id = user("testuser", NOW, null);
        retention.clearOld();
        assertNull(lastLoginIp(id));
        assertEquals("192.0.2.1", signupIp(id));
    }

    @Test
    void adminActionIpsFollowTheSameRule() {
        long admin = user("testuser", NOW, NOW);
        TestDatabase.makeAdmin(admin);
        long old = adminAction(admin, CUTOFF.minusSeconds(1));
        long exact = adminAction(admin, CUTOFF);
        long recent = adminAction(admin, NOW);

        assertEquals(new IpRetention.Cleared(0, 0, 1), retention.clearOld());
        assertNull(actionIp(old));
        assertEquals("198.51.100.7", actionIp(exact));
        assertEquals("198.51.100.7", actionIp(recent));
        // the action itself stays in the audit log
        assertEquals(3, TestDatabase.number("SELECT count(*) FROM admin_actions WHERE admin_id = ?", admin));
    }

    @Test
    void runningAgainChangesNothing() {
        user("testuser", CUTOFF.minusSeconds(1), CUTOFF.minusSeconds(1));
        assertEquals(new IpRetention.Cleared(1, 1, 0), retention.clearOld());
        assertEquals(new IpRetention.Cleared(0, 0, 0), retention.clearOld());
    }

    @Test
    void theNextDaysRunClearsWhatJustTurned90() {
        long id = user("testuser", CUTOFF, CUTOFF);
        retention.clearOld();
        assertEquals("192.0.2.1", signupIp(id));
        new IpRetention(TestDatabase.get(), Clock.fixed(NOW.plus(Duration.ofDays(1)), ZoneOffset.UTC)).clearOld();
        assertNull(signupIp(id));
        assertNull(lastLoginIp(id));
    }

    @Test
    void aFailedRunIsLoggedNotThrown() {
        // a pool that can't hand out connections, like a database that's down
        DataSource down = new BrokenDataSource();
        assertDoesNotThrow(() -> new IpRetention(down, Clock.fixed(NOW, ZoneOffset.UTC)).run());
    }

    /** Every connection attempt fails. */
    static final class BrokenDataSource implements DataSource {
        @Override
        public Connection getConnection() throws java.sql.SQLException {
            throw new java.sql.SQLException("database is down");
        }

        @Override
        public Connection getConnection(String user, String password) throws java.sql.SQLException {
            return getConnection();
        }

        @Override
        public java.io.PrintWriter getLogWriter() {
            return null;
        }

        @Override
        public void setLogWriter(java.io.PrintWriter out) {
        }

        @Override
        public void setLoginTimeout(int seconds) {
        }

        @Override
        public int getLoginTimeout() {
            return 0;
        }

        @Override
        public java.util.logging.Logger getParentLogger() {
            return java.util.logging.Logger.getGlobal();
        }

        @Override
        public <T> T unwrap(Class<T> iface) throws java.sql.SQLException {
            throw new java.sql.SQLException("not a wrapper");
        }

        @Override
        public boolean isWrapperFor(Class<?> iface) {
            return false;
        }
    }
}
