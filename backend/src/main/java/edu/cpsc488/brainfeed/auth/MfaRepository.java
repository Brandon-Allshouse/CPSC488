package edu.cpsc488.brainfeed.auth;

import edu.cpsc488.brainfeed.db.Database;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

/**
 * Reads and writes the two-step verification tables: {@code user_mfa}, {@code mfa_recovery_codes}
 * and {@code mfa_pending_logins} (see R__schema.sql). Holds no keys and does no crypto; secrets
 * arrive here already encrypted and codes already hashed ({@link Mfa} does that).
 */
public class MfaRepository {

    /** A user's stored secret (still encrypted) and whether setup has been confirmed. */
    record Secret(byte[] encrypted, boolean enabled) {
    }

    /** A pending login that's still valid: whose it is. */
    record PendingLogin(long userId) {
    }

    private final DataSource dataSource;

    /** Wired up in App. */
    public MfaRepository(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    /** The user's stored secret, confirmed or still waiting for setup, or empty if there's none. */
    Optional<Secret> findSecret(long userId) {
        String sql = "SELECT secret_encrypted, enabled_at IS NOT NULL AS enabled FROM user_mfa WHERE user_id = ?";
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next()
                        ? Optional.of(new Secret(rs.getBytes("secret_encrypted"), rs.getBoolean("enabled")))
                        : Optional.empty();
            }
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    /** Whether setup has been confirmed. */
    boolean isEnabled(long userId) {
        return findSecret(userId).map(Secret::enabled).orElse(false);
    }

    /**
     * Saves a new secret waiting for its first code, replacing any earlier unconfirmed one.
     * Does nothing and returns false if two-step verification is already on, so starting setup
     * again can never swap out a working secret.
     */
    boolean savePendingSecret(long userId, byte[] encrypted) {
        String sql = """
                INSERT INTO user_mfa (user_id, secret_encrypted) VALUES (?, ?)
                ON CONFLICT (user_id) DO UPDATE
                    SET secret_encrypted = EXCLUDED.secret_encrypted, last_used_step = NULL, created_at = now()
                    WHERE user_mfa.enabled_at IS NULL
                """;
        return update(sql, ps -> {
            ps.setLong(1, userId);
            ps.setBytes(2, encrypted);
        }) == 1;
    }

    /**
     * Records that a code for {@code step} was just used, but only if no code for this or a later
     * step was used before. One UPDATE checks and writes, so of two requests carrying the same
     * code at the same moment, only one can succeed. {@code enabled} picks which secret is
     * meant: the confirmed one (logins, turning it off) or the one waiting for setup.
     */
    boolean claimStep(long userId, long step, boolean enabled) {
        String sql = """
                UPDATE user_mfa SET last_used_step = ?
                WHERE user_id = ? AND (enabled_at IS NOT NULL) = ?
                  AND (last_used_step IS NULL OR last_used_step < ?)
                """;
        return update(sql, ps -> {
            ps.setLong(1, step);
            ps.setLong(2, userId);
            ps.setBoolean(3, enabled);
            ps.setLong(4, step);
        }) == 1;
    }

    /**
     * Finishes setup: turns two-step verification on and stores the new recovery code hashes, in
     * one transaction. The setup code's step is claimed in the same UPDATE. False if setup wasn't
     * waiting any more (turned on in another tab), the code was already used, or the stored secret
     * isn't {@code checkedSecret} any more: setup was started again in another tab after the code
     * was checked, and turning on a secret the code wasn't checked against could lock the user out.
     *
     * <p>Also ends every session of the account and any login waiting for a code, in the same
     * transaction: a device that got in with only the password (maybe someone else's) mustn't stay
     * signed in without ever giving a code. The caller starts a new session for this browser.
     */
    boolean enable(long userId, byte[] checkedSecret, long step, List<String> recoveryCodeHashes) {
        return Database.inTransaction(dataSource, conn -> {
            try (PreparedStatement ps = conn.prepareStatement("""
                    UPDATE user_mfa SET enabled_at = now(), last_used_step = ?
                    WHERE user_id = ? AND enabled_at IS NULL AND secret_encrypted = ?
                      AND (last_used_step IS NULL OR last_used_step < ?)
                    """)) {
                ps.setLong(1, step);
                ps.setLong(2, userId);
                ps.setBytes(3, checkedSecret);
                ps.setLong(4, step);
                if (ps.executeUpdate() != 1) {
                    return false;
                }
            }
            insertRecoveryCodes(conn, userId, recoveryCodeHashes);
            try (PreparedStatement ps = conn.prepareStatement(
                    "WITH pending AS (DELETE FROM mfa_pending_logins WHERE user_id = ?) "
                            + "DELETE FROM sessions WHERE user_id = ?")) {
                ps.setLong(1, userId);
                ps.setLong(2, userId);
                ps.executeUpdate();
            }
            return true;
        });
    }

    /**
     * Uses up one recovery code. Only counts while two-step verification is on, and the UPDATE
     * only matches an unused code, so the same code can't work twice, even sent twice at once.
     */
    boolean useRecoveryCode(long userId, String codeHash) {
        String sql = """
                UPDATE mfa_recovery_codes SET used_at = now()
                WHERE user_id = ? AND code_hash = ? AND used_at IS NULL
                  AND EXISTS (SELECT 1 FROM user_mfa m WHERE m.user_id = ? AND m.enabled_at IS NOT NULL)
                """;
        return update(sql, ps -> {
            ps.setLong(1, userId);
            ps.setString(2, codeHash);
            ps.setLong(3, userId);
        }) == 1;
    }

    /** How many of the user's recovery codes are still unused. */
    int recoveryCodesLeft(long userId) {
        String sql = "SELECT count(*) FROM mfa_recovery_codes WHERE user_id = ? AND used_at IS NULL";
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getInt(1);
            }
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * Throws away every old recovery code, used or not, and stores the new set. False, changing
     * nothing, if two-step verification is off. The user_mfa row is locked first, so two requests
     * at once can't both delete and then both insert (20 working codes), and turning it off at the
     * same moment can't leave codes behind.
     */
    boolean replaceRecoveryCodes(long userId, List<String> codeHashes) {
        return Database.inTransaction(dataSource, conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT 1 FROM user_mfa WHERE user_id = ? AND enabled_at IS NOT NULL FOR UPDATE")) {
                ps.setLong(1, userId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        return false;
                    }
                }
            }
            insertRecoveryCodes(conn, userId, codeHashes);
            return true;
        });
    }

    /** Turns two-step verification off: the secret, every recovery code and any half-finished login go. */
    void disable(long userId) {
        Database.inTransaction(dataSource, conn -> {
            for (String sql : List.of("DELETE FROM user_mfa WHERE user_id = ?",
                    "DELETE FROM mfa_recovery_codes WHERE user_id = ?",
                    "DELETE FROM mfa_pending_logins WHERE user_id = ?")) {
                try (PreparedStatement ps = conn.prepareStatement(sql)) {
                    ps.setLong(1, userId);
                    ps.executeUpdate();
                }
            }
            return null;
        });
    }

    /** Starts a login that's waiting for its code. Returns the raw token for the cookie. */
    String createPendingLogin(long userId, Duration lifetime) {
        String token = SessionRepository.newToken();
        update("INSERT INTO mfa_pending_logins (token_hash, user_id, expires_at) VALUES (?, ?, ?)", ps -> {
            ps.setString(1, SessionRepository.hash(token));
            ps.setLong(2, userId);
            ps.setObject(3, OffsetDateTime.now().plus(lifetime));
        });
        return token;
    }

    /** The pending login for this raw token, if it exists and hasn't expired. Only the hash is looked up. */
    Optional<PendingLogin> findPendingLogin(String token) {
        String sql = "SELECT user_id FROM mfa_pending_logins WHERE token_hash = ? AND expires_at > now()";
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, SessionRepository.hash(token));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(new PendingLogin(rs.getLong(1))) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * Uses up a pending login after its code was right. Deleting it is what makes it single-use:
     * only one request can delete the row, so only one gets a session.
     */
    boolean consumePendingLogin(String token) {
        return update("DELETE FROM mfa_pending_logins WHERE token_hash = ? AND expires_at > now()",
                ps -> ps.setString(1, SessionRepository.hash(token))) == 1;
    }

    /**
     * Counts a wrong code against a pending login, deleting it at {@code maxAttempts}, so each
     * correct password buys only a few code guesses. Returns false once it's gone.
     */
    boolean failPendingLogin(String token, int maxAttempts) {
        String hash = SessionRepository.hash(token);
        return Database.inTransaction(dataSource, conn -> {
            int attempts;
            try (PreparedStatement ps = conn.prepareStatement("""
                    UPDATE mfa_pending_logins SET failed_attempts = failed_attempts + 1
                    WHERE token_hash = ? AND expires_at > now() AND failed_attempts < ?
                    RETURNING failed_attempts
                    """)) {
                ps.setString(1, hash);
                ps.setInt(2, maxAttempts);
                try (ResultSet rs = ps.executeQuery()) {
                    // No row updated means it expired, was already ended, or is at the limit:
                    // treat it as gone.
                    attempts = rs.next() ? rs.getInt(1) : maxAttempts;
                }
            }
            if (attempts < maxAttempts) {
                return true;
            }
            try (PreparedStatement ps = conn.prepareStatement("DELETE FROM mfa_pending_logins WHERE token_hash = ?")) {
                ps.setString(1, hash);
                ps.executeUpdate();
            }
            return false;
        });
    }

    /** Ends a pending login, expired or not. */
    void deletePendingLogin(String token) {
        update("DELETE FROM mfa_pending_logins WHERE token_hash = ?", ps -> ps.setString(1, SessionRepository.hash(token)));
    }

    /** Housekeeping, like SessionRepository.deleteExpired: expired rows are already ignored. */
    void deleteExpiredPendingLogins() {
        update("DELETE FROM mfa_pending_logins WHERE expires_at <= now()", ps -> { });
    }

    /** Replaces all of the user's recovery codes with these, on the caller's transaction. */
    private static void insertRecoveryCodes(Connection conn, long userId, List<String> codeHashes) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("DELETE FROM mfa_recovery_codes WHERE user_id = ?")) {
            ps.setLong(1, userId);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO mfa_recovery_codes (user_id, code_hash) VALUES (?, ?)")) {
            for (String hash : codeHashes) {
                ps.setLong(1, userId);
                ps.setString(2, hash);
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    /** Fills in a statement's {@code ?} placeholders. Like a lambda, but allowed to throw SQLException. */
    private interface Binder {
        /** Sets the parameters on {@code ps}. */
        void bind(PreparedStatement ps) throws SQLException;
    }

    /** Runs one INSERT, UPDATE or DELETE on its own connection. Returns how many rows changed. */
    private int update(String sql, Binder binder) {
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            binder.bind(ps);
            return ps.executeUpdate();
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }
}
