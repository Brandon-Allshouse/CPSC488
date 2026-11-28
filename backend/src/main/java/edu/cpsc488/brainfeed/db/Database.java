package edu.cpsc488.brainfeed.db;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;

/** Creates the Postgres connection pool and keeps the schema up to date. */
public final class Database {

    private Database() {
    }

    /** Opens the connection pool (at most 10 connections). */
    public static HikariDataSource connect(String url, String user, String password) {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(url);
        config.setUsername(user);
        config.setPassword(password);
        config.setMaximumPoolSize(10);
        config.setPoolName("brainfeed");
        return new HikariDataSource(config);
    }

    /**
     * Runs any SQL files in src/main/resources/db/migration that haven't been applied to this
     * database yet, in version order. Called on every startup.
     *
     * <p>To change the schema, add a new file named {@code V<next number>__description.sql}.
     * Never edit a migration that has already been run on anyone's database: Flyway stores a
     * checksum of each applied file and will refuse to start if it changes.
     */
    public static void migrate(DataSource dataSource) {
        Flyway flyway = Flyway.configure()
                .dataSource(dataSource)
                .locations("classpath:db/migration")
                .load();
        refuseOldMigrationHistory(flyway);
        flyway.migrate();
    }

    // The first of the 16 original migrations, which were merged into V1__schema.sql on 2026-11-28.
    static final String OLD_FIRST_MIGRATION = "V1__users_and_sessions.sql";

    static final String OLD_DATABASE_MESSAGE = """
            Your database was made with the old migration files (V1__users_and_sessions.sql to \
            V16__learning_progress.sql), which were merged into V1__schema.sql on 2026-11-28. \
            Reset your local database once (this deletes its data): docker compose down, then \
            docker volume rm brainfeed_brainfeed-pgdata, then docker compose up --build. \
            See "Database migrations" in the README.""";

    /**
     * Stops startup on a database made before the migrations were merged. Flyway would fail there
     * anyway, but with a checksum error that doesn't say what to do. Nothing is dropped or repaired
     * here: deleting someone's data is their call.
     */
    private static void refuseOldMigrationHistory(Flyway flyway) {
        for (MigrationInfo applied : flyway.info().applied()) {
            if (OLD_FIRST_MIGRATION.equals(applied.getScript())) {
                throw new IllegalStateException(OLD_DATABASE_MESSAGE);
            }
        }
    }

    /** Work done inside {@link #inTransaction}. Like a lambda, but allowed to throw SQLException. */
    public interface TransactionWork<T> {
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
                conn.rollback();
                throw e;
            } finally {
                conn.setAutoCommit(true);
            }
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }
}
