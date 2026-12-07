package edu.cpsc488.brainfeed.db;

import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * A database made before the schema became one repeatable file (its history lists the old
 * versioned files, and it's missing what was added since) must start, catch up, and keep its
 * data. Runs in its own schema inside the test database, so the other database tests are left alone.
 */
class DatabaseMigrationTest {

    private static final String SCHEMA = "old_database_test";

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

        // Turn it into what a database from the old V1__schema.sql looked like: no missed-questions
        // tables, the old leaderboard index, none of the later foreign key indexes, and a history of
        // versioned files we no longer have.
        TestDatabase.exec("DROP TABLE " + SCHEMA + ".missed_question_clears");
        TestDatabase.exec("DROP TABLE " + SCHEMA + ".missed_question_schedule");
        TestDatabase.exec("DROP INDEX " + SCHEMA + ".quiz_attempts_scores_idx");
        TestDatabase.exec("CREATE INDEX quiz_attempts_answered_at_idx ON " + SCHEMA + ".quiz_attempts (answered_at)");
        TestDatabase.exec("DROP INDEX " + SCHEMA + ".topics_created_by_idx, " + SCHEMA + ".admin_actions_admin_id_idx, "
                + SCHEMA + ".banned_videos_banned_by_idx, " + SCHEMA + ".banned_topic_names_banned_by_idx");
        // nor the daily goal and streak freezes (added 2026-12-07)
        TestDatabase.exec("DROP TABLE " + SCHEMA + ".flashcard_review_days, " + SCHEMA + ".streak_freezes_used");
        TestDatabase.exec("ALTER TABLE " + SCHEMA + ".users DROP COLUMN daily_goal");
        TestDatabase.exec("ALTER TABLE " + SCHEMA + ".quiz_streaks DROP COLUMN freezes_held");
        TestDatabase.exec("DELETE FROM " + SCHEMA + ".flyway_schema_history");
        TestDatabase.exec("INSERT INTO " + SCHEMA + ".flyway_schema_history"
                + " (installed_rank, version, description, type, script, checksum, installed_by, execution_time, success)"
                + " VALUES (1, '1', 'users and sessions', 'SQL', 'V1__users_and_sessions.sql', 111, 'testuser', 5, true),"
                + " (2, '16', 'learning progress', 'SQL', 'V16__learning_progress.sql', 222, 'testuser', 5, true)");

        // and some data that has to survive
        TestDatabase.exec("INSERT INTO " + SCHEMA + ".users (email, username, password_hash) VALUES (?, ?, ?)",
                "test@sru.edu", "testuser", TestDatabase.FAKE_HASH);
        TestDatabase.exec("INSERT INTO " + SCHEMA + ".topics (name, search_query, source) VALUES ('Black Holes', 'black holes explained', 'ai')");
    }

    @AfterEach
    void cleanUp() {
        oldDatabase.close();
        TestDatabase.exec("DROP SCHEMA IF EXISTS " + SCHEMA + " CASCADE");
    }

    private long count(String sql) {
        return TestDatabase.number(sql.replace("{s}", SCHEMA));
    }

    @Test
    void anOldDatabaseStartsAndCatchesUp() {
        Database.migrate(oldDatabase);

        assertEquals(1, count("SELECT count(*) FROM pg_tables WHERE schemaname = '{s}' AND tablename = 'missed_question_clears'"));
        assertEquals(1, count("SELECT count(*) FROM pg_tables WHERE schemaname = '{s}' AND tablename = 'missed_question_schedule'"));
        assertEquals(1, count("SELECT count(*) FROM pg_indexes WHERE schemaname = '{s}' AND indexname = 'quiz_attempts_scores_idx'"));
        assertEquals(0, count("SELECT count(*) FROM pg_indexes WHERE schemaname = '{s}' AND indexname = 'quiz_attempts_answered_at_idx'"));
        // the foreign key indexes added 2026-11-29 reach databases that already have the tables
        assertEquals(4, count("SELECT count(*) FROM pg_indexes WHERE schemaname = '{s}' AND indexname IN "
                + "('topics_created_by_idx', 'admin_actions_admin_id_idx', 'banned_videos_banned_by_idx', 'banned_topic_names_banned_by_idx')"));
        assertEquals(1, count("SELECT count(*) FROM {s}.flyway_schema_history WHERE script = 'R__schema.sql' AND success"));
        assertEquals(2, count("SELECT count(*) FROM pg_tables WHERE schemaname = '{s}' AND tablename IN "
                + "('flashcard_review_days', 'streak_freezes_used')"));
        assertEquals(2, count("SELECT count(*) FROM pg_constraint c JOIN pg_namespace n ON n.oid = c.connamespace "
                + "WHERE n.nspname = '{s}' AND c.conname IN ('users_daily_goal_allowed', 'quiz_streaks_freezes_held_range')"));
    }

    @Test
    void catchingUpKeepsTheData() {
        long topicsBefore = count("SELECT count(*) FROM {s}.topics");
        Database.migrate(oldDatabase);

        assertEquals(1, count("SELECT count(*) FROM {s}.users WHERE username = 'testuser'"));
        // the existing account gets the default goal
        assertEquals(5, count("SELECT daily_goal FROM {s}.users WHERE username = 'testuser'"));
        assertEquals(1, count("SELECT count(*) FROM {s}.topics WHERE name = 'Black Holes'"));
        // the seeded topics weren't added a second time
        assertEquals(topicsBefore, count("SELECT count(*) FROM {s}.topics"));
        // and the id counter didn't go back below the AI topic, which would break the next insert
        // (the seeds from 1,000,001 up are deliberately out of its range)
        assertEquals(count("SELECT max(id) FROM {s}.topics WHERE id < 1000000"), count("SELECT last_value FROM {s}.topics_id_seq"));
    }

    @Test
    void startingAgainAfterCatchingUpChangesNothing() {
        Database.migrate(oldDatabase);
        long historyRows = count("SELECT count(*) FROM {s}.flyway_schema_history");

        Database.migrate(oldDatabase);

        // the file didn't change, so Flyway doesn't run it again
        assertEquals(historyRows, count("SELECT count(*) FROM {s}.flyway_schema_history"));
    }

    @Test
    void anOldQuickReadsTableGetsSourcesAndKeepsItsReadings() {
        // topic_readings as it was before Wikibooks, Wikiversity and arXiv: one row per topic
        TestDatabase.exec("DROP TABLE " + SCHEMA + ".topic_readings CASCADE");
        TestDatabase.exec("CREATE TABLE " + SCHEMA + ".topic_readings (topic_id INT PRIMARY KEY REFERENCES " + SCHEMA
                + ".topics (id) ON DELETE CASCADE, page_id BIGINT CHECK (page_id > 0), title TEXT, extract TEXT,"
                + " fetched_at TIMESTAMPTZ NOT NULL DEFAULT now(), refresh_requested BOOLEAN NOT NULL DEFAULT false,"
                + " CONSTRAINT topic_readings_found_or_not CHECK ((page_id IS NULL AND title IS NULL AND extract IS NULL)"
                + " OR (page_id IS NOT NULL AND title IS NOT NULL AND extract IS NOT NULL)))");
        TestDatabase.exec("INSERT INTO " + SCHEMA + ".topic_readings (topic_id, page_id, title, extract) VALUES (2, 18831, 'Mathematics', 'Math text.')");
        TestDatabase.exec("INSERT INTO " + SCHEMA + ".topic_readings (topic_id) VALUES (3)");

        Database.migrate(oldDatabase);

        // the rows are Wikipedia's, numbered, and the key is now topic and source
        assertEquals(2, count("SELECT count(*) FROM {s}.topic_readings WHERE source = 'wikipedia' AND id IS NOT NULL AND NOT hidden"));
        assertEquals(1, count("SELECT count(*) FROM {s}.topic_readings WHERE topic_id = 2 AND page_id = 18831"));
        assertEquals(2, count("SELECT array_length(conkey, 1) FROM pg_constraint WHERE conrelid = '{s}.topic_readings'::regclass AND contype = 'p'"));
        TestDatabase.exec("INSERT INTO " + SCHEMA + ".topic_readings (topic_id, source, item_key, title, extract) VALUES (2, 'arxiv', '1312.3824', 'Spinors', 'Text.')");
        assertEquals(3, count("SELECT count(DISTINCT id) FROM {s}.topic_readings"));
    }

    @Test
    void anOldCheckpointsTableGetsKindsAndKeepsItsRows() {
        // mastery_checkpoints as it was before placements: no kind, from_level 1-4 only
        TestDatabase.exec("ALTER TABLE " + SCHEMA + ".mastery_checkpoints DROP COLUMN kind");
        TestDatabase.exec("ALTER TABLE " + SCHEMA + ".mastery_checkpoints DROP CONSTRAINT IF EXISTS mastery_checkpoints_from_level_check");
        TestDatabase.exec("ALTER TABLE " + SCHEMA + ".mastery_checkpoints ADD CONSTRAINT mastery_checkpoints_from_level_check"
                + " CHECK (from_level BETWEEN 1 AND 4)");
        TestDatabase.exec("INSERT INTO " + SCHEMA + ".mastery_checkpoints (user_id, topic_id, from_level, expires_at)"
                + " SELECT id, 2, 1, now() + interval '30 minutes' FROM " + SCHEMA + ".users");

        Database.migrate(oldDatabase);

        assertEquals(1, count("SELECT count(*) FROM {s}.mastery_checkpoints WHERE kind = 'level' AND from_level = 1"));
        TestDatabase.exec("UPDATE " + SCHEMA + ".mastery_checkpoints SET finished_at = now(), result = 'expired'");
        TestDatabase.exec("INSERT INTO " + SCHEMA + ".mastery_checkpoints (user_id, topic_id, kind, from_level, expires_at)"
                + " SELECT id, 2, 'placement', 0, now() + interval '30 minutes' FROM " + SCHEMA + ".users");
        assertEquals(1, count("SELECT count(*) FROM {s}.mastery_checkpoints WHERE kind = 'placement'"));
        assertThrows(RuntimeException.class, () -> TestDatabase.exec("INSERT INTO " + SCHEMA
                + ".mastery_checkpoints (user_id, topic_id, kind, from_level, expires_at, finished_at, result)"
                + " SELECT id, 2, 'level', 0, now() + interval '30 minutes', now(), 'expired' FROM " + SCHEMA + ".users"));
    }
}
