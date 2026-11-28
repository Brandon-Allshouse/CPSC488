package edu.cpsc488.brainfeed.db;

import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A database made before the migrations were merged into V1__schema.sql should stop startup with
 * a message that says how to reset it. Runs in its own schema inside the test database, so the
 * other database tests are left alone.
 */
class DatabaseMigrationTest {

    private static final String SCHEMA = "old_migrations_test";

    private HikariDataSource oldDatabase;

    @BeforeEach
    void makeAnOldDatabase() {
        HikariDataSource test = (HikariDataSource) TestDatabase.get();
        TestDatabase.exec("DROP SCHEMA IF EXISTS " + SCHEMA + " CASCADE");
        TestDatabase.exec("CREATE SCHEMA " + SCHEMA);
        // Flyway works in the connection's current schema, so this pool sees only the new schema.
        oldDatabase = Database.connect(test.getJdbcUrl() + "?currentSchema=" + SCHEMA,
                test.getUsername(), test.getPassword());
        Database.migrate(oldDatabase);

        // Make its history look like the old files ran: the old V1 plus a V16 we don't have.
        TestDatabase.exec("UPDATE " + SCHEMA + ".flyway_schema_history"
                + " SET script = ?, description = 'users and sessions', checksum = 12345 WHERE version = '1'",
                Database.OLD_FIRST_MIGRATION);
        TestDatabase.exec("INSERT INTO " + SCHEMA + ".flyway_schema_history"
                + " (installed_rank, version, description, type, script, checksum, installed_by, execution_time, success)"
                + " VALUES (16, '16', 'learning progress', 'SQL', 'V16__learning_progress.sql', 678, 'testuser', 5, true)");
    }

    @AfterEach
    void cleanUp() {
        oldDatabase.close();
        TestDatabase.exec("DROP SCHEMA IF EXISTS " + SCHEMA + " CASCADE");
    }

    @Test
    void refusesToStartOnAnOldDatabaseAndSaysHowToReset() {
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> Database.migrate(oldDatabase));

        assertEquals(Database.OLD_DATABASE_MESSAGE, e.getMessage());
        assertTrue(e.getMessage().contains("docker volume rm brainfeed_brainfeed-pgdata"));
    }

    @Test
    void leavesTheOldHistoryAlone() {
        String history = "SELECT count(*) FROM " + SCHEMA + ".flyway_schema_history";
        long before = TestDatabase.number(history);
        assertThrows(IllegalStateException.class, () -> Database.migrate(oldDatabase));

        // no repair or cleanup behind the developer's back
        assertEquals(before, TestDatabase.number(history));
        assertEquals(Database.OLD_FIRST_MIGRATION,
                TestDatabase.text("SELECT script FROM " + SCHEMA + ".flyway_schema_history WHERE version = '1'"));
    }
}
