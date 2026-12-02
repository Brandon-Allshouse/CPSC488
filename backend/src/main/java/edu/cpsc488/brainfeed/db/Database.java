package edu.cpsc488.brainfeed.db;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.flywaydb.core.Flyway;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;
import java.time.Duration;
import java.util.Set;

/** Creates the Postgres connection pool and keeps the schema up to date. */
public final class Database {

    /** Static helpers only. */
    private Database() {
    }

    /** How long a request waits for a free database connection before giving up. */
    public static final Duration CONNECTION_TIMEOUT = Duration.ofSeconds(5);

    /** Connections in the pool unless DB_POOL_SIZE says otherwise. Plenty for a class-sized site. */
    public static final int DEFAULT_POOL_SIZE = 10;

    // A cause chain longer than this is treated as looping back on itself.
    private static final int MAX_CAUSE_DEPTH = 20;
    // Postgres SQLSTATEs for "can't talk to the database": class 08 is a connection problem, and
    // 57P01-57P03 are the server shutting down or not accepting connections yet.
    private static final String CONNECTION_EXCEPTION_CLASS = "08";
    private static final Set<String> SERVER_GOING_AWAY = Set.of("57P01", "57P02", "57P03");

    /** Opens the connection pool with {@link #DEFAULT_POOL_SIZE} connections. */
    public static HikariDataSource connect(String url, String user, String password) {
        return connect(url, user, password, DEFAULT_POOL_SIZE);
    }

    /** Opens the connection pool with at most {@code poolSize} connections (DB_POOL_SIZE). */
    public static HikariDataSource connect(String url, String user, String password, int poolSize) {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(url);
        config.setUsername(user);
        config.setPassword(password);
        config.setMaximumPoolSize(poolSize);
        config.setPoolName("brainfeed");
        // Hikari's default is to wait 30 s for a connection. When the database is down that left
        // every request hanging for half a minute; 5 s is plenty for a healthy pool and fails fast
        // otherwise, so the user sees "try again" instead of a spinner.
        config.setConnectionTimeout(CONNECTION_TIMEOUT.toMillis());
        return new HikariDataSource(config);
    }

    /**
     * Brings the database up to date with {@code db/migration/R__schema.sql}, the one schema file.
     * Called on every startup.
     *
     * <p>It's a Flyway "repeatable" migration: Flyway runs it again whenever its checksum changes,
     * on new and existing databases alike, so the file is written to be safe to run twice (see its
     * header). To change the schema, edit that file; never add another one (SchemaTest checks).
     */
    public static void migrate(DataSource dataSource) {
        Flyway.configure()
                .dataSource(dataSource)
                .locations("classpath:db/migration")
                // Databases made before 2026-11-28 list the old versioned files (V1__... to V16__...,
                // then V1__schema.sql to V3__...) in their history. Those files are gone, and
                // R__schema.sql brings those databases up to date by itself, so the old rows are
                // only history. Without this Flyway would refuse to start on them.
                .ignoreMigrationPatterns("*:missing", "*:future")
                .load()
                .migrate();
    }

    /**
     * True if {@code error} (or anything that caused it) means the database couldn't be reached,
     * rather than a bug in our SQL. Repositories wrap SQLExceptions in RuntimeExceptions, so the
     * whole cause chain is checked. Covers the pool timing out waiting for a connection and
     * Postgres's "connection exception" (SQLSTATE class 08) and "server shutting down" (57P01-57P03)
     * codes, which is what a stopped or restarting database gives.
     */
    public static boolean isUnreachable(Throwable error) {
        // a depth cap, so a cause chain that loops back on itself can't spin forever
        Throwable e = error;
        for (int depth = 0; e != null && depth < MAX_CAUSE_DEPTH; depth++, e = e.getCause()) {
            if (e instanceof SQLTransientConnectionException) {
                return true;
            }
            if (e instanceof SQLException sql && sql.getSQLState() != null) {
                String state = sql.getSQLState();
                if (state.startsWith(CONNECTION_EXCEPTION_CLASS) || SERVER_GOING_AWAY.contains(state)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Work done inside {@link #inTransaction}. Like a lambda, but allowed to throw SQLException. */
    public interface TransactionWork<T> {
        /** Does the work on {@code conn}, which is already inside the transaction. */
        T run(Connection conn) throws SQLException;
    }

    /**
     * Runs {@code work} on one connection as a single transaction: committed if it returns, rolled
     * back if it throws (including an ApiException, so a "list is full" error never leaves half a
     * change behind). The connection goes back to the pool in autocommit mode either way.
     *
     * <p>Used for the per-user limits (saved videos, playlists): the work first locks the row that
     * owns the list with {@code SELECT ... FOR NO KEY UPDATE}, so two requests at once take turns
     * instead of both counting 499 and both inserting. That lock waits only for other limit checks
     * on the same row; it doesn't block normal writes that just reference the row.
     */
    public static <T> T inTransaction(DataSource dataSource, TransactionWork<T> work) {
        try (Connection conn = dataSource.getConnection()) {
            conn.setAutoCommit(false);
            try {
                T result = work.run(conn);
                conn.commit();
                return result;
            } catch (SQLException | RuntimeException e) {
                // On a broken connection the rollback fails too; the original error is the one
                // that matters (e.g. a 409 must stay a 409), so the rollback's is only attached.
                try {
                    conn.rollback();
                } catch (SQLException rollbackFailed) {
                    e.addSuppressed(rollbackFailed);
                }
                throw e;
            } finally {
                conn.setAutoCommit(true);
            }
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }
}
