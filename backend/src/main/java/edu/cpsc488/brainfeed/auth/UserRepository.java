package edu.cpsc488.brainfeed.auth;

import edu.cpsc488.brainfeed.ApiException;
import edu.cpsc488.brainfeed.ClientIp;
import edu.cpsc488.brainfeed.db.Database;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.Optional;

/**
 * Reads and writes the {@code users} table. All SQL uses {@code ?} placeholders; never build SQL
 * by concatenating strings, since that's how SQL injection happens.
 */
public class UserRepository {

    // Postgres error code for "duplicate value in a unique index".
    private static final String UNIQUE_VIOLATION = "23505";

    /**
     * A user plus their password hash. It's package-private, so only auth code can see password
     * hashes. Everything outside this package, including API responses, gets a plain {@link User}.
     */
    record Credentials(User user, String passwordHash, boolean banned, boolean mfaEnabled) {
    }

    // Whether two-step verification is on comes with the user's row, so a login needs one query
    // to know whether to ask for a code.
    private static final String SELECT_CREDENTIALS = """
            SELECT u.*, EXISTS (SELECT 1 FROM user_mfa m WHERE m.user_id = u.id AND m.enabled_at IS NOT NULL)
                AS mfa_enabled
            FROM users u
            """;

    private final DataSource dataSource;

    /** Wired up in App. */
    public UserRepository(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    /**
     * Banned users are treated as missing, so a session that somehow outlived the ban still can't
     * be used. Re-read on every request, so taking admin away or banning works right away.
     */
    public Optional<User> findById(long id) {
        return findCredentials(SELECT_CREDENTIALS + "WHERE u.id = ? AND u.banned_at IS NULL", ps -> ps.setLong(1, id))
                .map(Credentials::user);
    }

    /** {@code email} must already be lowercased, which is how emails are stored. */
    Optional<Credentials> findByEmail(String email) {
        return findCredentials(SELECT_CREDENTIALS + "WHERE u.email = ?", ps -> ps.setString(1, email));
    }

    /**
     * Inserts a new user. Callers must validate the inputs first; the database's CHECK constraints
     * will also reject bad data, but with an unfriendly 500 error.
     *
     * @throws ApiException 409 if the email or username is already taken
     */
    User create(String email, String username, String passwordHash, String ip) {
        // Signing up logs the new user in, so it also counts as their last login.
        String sql = """
                INSERT INTO users (email, username, password_hash, signup_ip, last_login_ip, last_login_at)
                VALUES (?, ?, ?, CAST(? AS inet), CAST(? AS inet), now())
                RETURNING *
                """;
        String storedIp = ClientIp.normalize(ip);
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, email);
            ps.setString(2, username);
            ps.setString(3, passwordHash);
            ps.setString(4, storedIp);
            ps.setString(5, storedIp);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return mapUser(rs);
            }
        } catch (SQLException e) {
            if (UNIQUE_VIOLATION.equals(e.getSQLState())) {
                // Postgres names the violated index in the message. "users_username_key" is
                // defined in R__schema.sql; rename both together.
                String detail = String.valueOf(e.getMessage());
                if (detail.contains("users_username_key")) {
                    throw ApiException.conflict("That username is already taken.");
                }
                throw ApiException.conflict("An account with that email already exists.");
            }
            throw new RuntimeException(e);
        }
    }

    /** Remembers where and when a user last logged in, for the admin page. */
    void recordLogin(long userId, String ip) {
        String sql = "UPDATE users SET last_login_ip = CAST(? AS inet), last_login_at = now() WHERE id = ?";
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, ClientIp.normalize(ip));
            ps.setLong(2, userId);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * Saves a new password hash and ends every session of the account, and any login still waiting
     * for its two-step code (Change password on the Account page). One statement, so the old
     * sessions can't outlive the old password if part of it fails. The caller checks the current
     * password and the rules, and hashes the new one.
     */
    void changePassword(long userId, String passwordHash) {
        String sql = "WITH ended AS (DELETE FROM sessions WHERE user_id = ?), "
                + "pending AS (DELETE FROM mfa_pending_logins WHERE user_id = ?) "
                + "UPDATE users SET password_hash = ? WHERE id = ?";
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            ps.setLong(2, userId);
            ps.setString(3, passwordHash);
            ps.setLong(4, userId);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * Changes a user's username (Change username on the Account page) and returns the updated user.
     * Callers must validate the username first.
     *
     * @throws ApiException 409 if someone else already has that username (ignoring case)
     * @throws ApiException 404 if the account no longer exists
     */
    User updateUsername(long userId, String username) {
        String sql = "UPDATE users SET username = ? WHERE id = ? RETURNING *";
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, username);
            ps.setLong(2, userId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw ApiException.notFound("Account not found.");
                }
                return mapUser(rs);
            }
        } catch (SQLException e) {
            // users_username_key is the only unique index this UPDATE can hit (see create above).
            if (UNIQUE_VIOLATION.equals(e.getSQLState())) {
                throw ApiException.conflict("That username is already taken.");
            }
            throw new RuntimeException(e);
        }
    }

    /** What {@link #delete} did. */
    enum Deleted { DELETED, LAST_ADMIN, NOT_FOUND }

    // Two admins deleting themselves at once could each see the other and both go, leaving none.
    // Taking this lock first makes the second one wait and then count again. Any fixed number
    // works as long as no other advisory lock uses it (AiTopicRepository uses its own).
    private static final long LAST_ADMIN_LOCK = 488_002;

    /**
     * Deletes an account for good (SECURITY.md gap 21). Every table that points at users cascades
     * or sets NULL (SchemaTest checks that), so sessions, interests, votes, playlists, notes,
     * history and scores go with it. The admin log keeps its entries for accountability, but
     * without the personal data: a ban or unban of this user no longer names them, and this
     * user's own admin actions lose their IP (admin_id is set to NULL by the foreign key). The
     * last admin can't be deleted, so there's always someone who can moderate.
     */
    Deleted delete(long userId) {
        return Database.inTransaction(dataSource, conn -> {
            Optional<Boolean> admin = isAdmin(conn, userId);
            if (admin.isEmpty()) {
                return Deleted.NOT_FOUND;
            }
            if (admin.get()) {
                if (!anotherAdminExists(conn, userId)) {
                    return Deleted.LAST_ADMIN;
                }
                forgetAdminActionIps(conn, userId);
            }
            unnameBanEntries(conn, userId);
            update(conn, "DELETE FROM users WHERE id = ?", userId);
            return Deleted.DELETED;
        });
    }

    /** Whether the user is an admin, or empty if there's no such user. */
    private static Optional<Boolean> isAdmin(Connection conn, long userId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("SELECT is_admin FROM users WHERE id = ?")) {
            ps.setLong(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(rs.getBoolean(1)) : Optional.empty();
            }
        }
    }

    /**
     * Whether some admin other than {@code userId} is left. Takes {@link #LAST_ADMIN_LOCK} first,
     * so two admins deleting themselves at once count one after the other.
     */
    private static boolean anotherAdminExists(Connection conn, long userId) throws SQLException {
        try (PreparedStatement lock = conn.prepareStatement("SELECT pg_advisory_xact_lock(?)")) {
            lock.setLong(1, LAST_ADMIN_LOCK);
            lock.execute();
        }
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT count(*) FROM users WHERE is_admin AND id <> ?")) {
            ps.setLong(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1) > 0;
            }
        }
    }

    /** A deleted admin's own actions keep their entries but lose the IP. */
    private static void forgetAdminActionIps(Connection conn, long userId) throws SQLException {
        // admin_deleted keeps their topic removals from looking like the AI review's
        update(conn, "UPDATE admin_actions SET ip = NULL, admin_deleted = true WHERE admin_id = ?", userId);
    }

    /** Bans and unbans of this user stop naming them. */
    private static void unnameBanEntries(Connection conn, long userId) throws SQLException {
        // AdminRepository.logUserAction writes the target as "username (#id)". right() rather
        // than LIKE, since "_" in a username would be a wildcard.
        try (PreparedStatement ps = conn.prepareStatement("""
                UPDATE admin_actions SET target = 'deleted account'
                WHERE action IN ('ban_user', 'unban_user') AND right(target, length(?)) = ?
                """)) {
            String suffix = " (#" + userId + ")";
            ps.setString(1, suffix);
            ps.setString(2, suffix);
            ps.executeUpdate();
        }
    }

    /** Runs an UPDATE or DELETE whose only parameter is the user id. */
    private static void update(Connection conn, String sql, long userId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            ps.executeUpdate();
        }
    }

    /** Fills in a statement's {@code ?} placeholders. Like a lambda, but allowed to throw SQLException. */
    private interface Binder {
        /** Sets the parameters on {@code ps}. */
        void bind(PreparedStatement ps) throws SQLException;
    }

    /**
     * Runs a query built on {@link #SELECT_CREDENTIALS} and maps the first row, with the password
     * hash and the ban and two-step flags.
     */
    private Optional<Credentials> findCredentials(String sql, Binder binder) {
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            binder.bind(ps);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                return Optional.of(new Credentials(mapUser(rs), rs.getString("password_hash"),
                        rs.getObject("banned_at") != null, rs.getBoolean("mfa_enabled")));
            }
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    // Also used by SessionRepository.findUser, which reads the user in the session lookup.
    static User mapUser(ResultSet rs) throws SQLException {
        return new User(
                rs.getLong("id"),
                rs.getString("email"),
                rs.getString("username"),
                rs.getObject("created_at", OffsetDateTime.class),
                rs.getBoolean("is_admin"));
    }
}
