package edu.cpsc488.brainfeed.db;

import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A database from before the Cybersecurity, IT and AI subjects, where people had already typed
 * topics with some of the new seeds' names, gets the new catalog without losing anything. Runs in
 * its own schema like DatabaseMigrationTest, so the shared test catalog is left alone.
 */
class SeedUpgradeTest {

    private static final String SCHEMA = "seed_upgrade_test";

    private HikariDataSource oldDatabase;
    private long cryptography;
    private long informationTechnology;
    private long cloudComputing;
    private long awsBasics;
    private long cissp;

    @BeforeEach
    void makeADatabaseFromBeforeTheNewSubjects() {
        HikariDataSource test = (HikariDataSource) TestDatabase.get();
        TestDatabase.exec("DROP SCHEMA IF EXISTS " + SCHEMA + " CASCADE");
        TestDatabase.exec("CREATE SCHEMA " + SCHEMA);
        oldDatabase = Database.connect(test.getJdbcUrl() + "?currentSchema=" + SCHEMA,
                test.getUsername(), test.getPassword());
        Database.migrate(oldDatabase);

        // Undo the new catalog: Cybersecurity and Machine Learning back under Programming, no new
        // seeds, and the counter where the old file left it.
        exec("UPDATE {s}.topics SET parent_id = 1 WHERE id = 38");
        exec("DELETE FROM {s}.topics WHERE id > 1000000");
        exec("UPDATE {s}.topics SET parent_id = 1 WHERE id = 37");
        exec("ALTER SEQUENCE {s}.topics_id_seq NO MAXVALUE");
        exec("SELECT setval('{s}.topics_id_seq', 121)");

        // Typed topics from back then, some with names the new seeds use.
        exec("INSERT INTO {s}.users (email, username, password_hash) VALUES ('test@sru.edu', 'testuser', ?)",
                TestDatabase.FAKE_HASH);
        cryptography = addAi("Cryptography", "(SELECT id FROM {s}.topics WHERE name = 'Explore')");
        informationTechnology = addAi("Information Technology", "1");
        cloudComputing = addAi("Cloud Computing", "NULL");
        awsBasics = addAi("AWS Basics", String.valueOf(cloudComputing));
        cissp = addAi("CISSP", "20");
        exec("INSERT INTO {s}.user_interests (user_id, topic_id) SELECT id, ? FROM {s}.users", cryptography);
        exec("INSERT INTO {s}.videos (youtube_id, topic_id, title, channel_title, published_at) "
                + "VALUES ('crypto00001', ?, 'Video crypto', 'Test Channel', now())", cryptography);
    }

    @AfterEach
    void cleanUp() {
        oldDatabase.close();
        TestDatabase.exec("DROP SCHEMA IF EXISTS " + SCHEMA + " CASCADE");
    }

    private void exec(String sql, Object... params) {
        TestDatabase.exec(sql.replace("{s}", SCHEMA), params);
    }

    private long number(String sql, Object... params) {
        return TestDatabase.number(sql.replace("{s}", SCHEMA), params);
    }

    private String text(String sql, Object... params) {
        return TestDatabase.text(sql.replace("{s}", SCHEMA), params);
    }

    // Adds a reviewed AI topic in the scratch schema ({s}) and returns its id.
    private long addAi(String name, String parentSql) {
        return number("INSERT INTO {s}.topics (name, search_query, source, parent_id, reviewed_at) "
                + "VALUES (?, 'x explained', 'ai', " + parentSql + ", now()) RETURNING id", name);
    }

    // Where a topic ended up: "<parent name> <source>", with - for no parent.
    private String place(long id) {
        return text("SELECT coalesce(p.name, '-') || ' ' || t.source FROM {s}.topics t "
                + "LEFT JOIN {s}.topics p ON p.id = t.parent_id WHERE t.id = ?", id);
    }

    // Every topic row as text, to check that running the script again changes nothing.
    private String snapshot() {
        return text("SELECT string_agg(id || ' ' || name || ' ' || coalesce(parent_id::text, '-') || ' ' || source, "
                + "E'\\n' ORDER BY id) FROM {s}.topics");
    }

    @Test
    void theOldSubSubjectsMoveToTheirNewSubjects() throws Exception {
        SchemaTest.runSchemaFile(oldDatabase);
        assertEquals("- seeded", place(37));
        assertEquals("AI and Data Science seeded", place(38));
        assertEquals(1000009, number("SELECT id FROM {s}.topics WHERE name = 'Security Certifications' AND parent_id = 37"));
    }

    @Test
    void aTypedTopicWithASeedsNameBecomesThatSeedAndKeepsItsId() throws Exception {
        SchemaTest.runSchemaFile(oldDatabase);
        // same row, so the follower and the video are still there
        assertEquals("Cybersecurity seeded", place(cryptography));
        assertEquals(1, number("SELECT count(*) FROM {s}.topics WHERE lower(name) = 'cryptography'"));
        assertEquals(0, number("SELECT count(*) FROM {s}.topics WHERE id = 1000004"));
        assertEquals(1, number("SELECT count(*) FROM {s}.user_interests WHERE topic_id = ?", cryptography));
        assertEquals(1, number("SELECT count(*) FROM {s}.videos WHERE topic_id = ?", cryptography));
        assertEquals("cryptography explained", text("SELECT search_query FROM {s}.topics WHERE id = ?", cryptography));

        // a typed sub-topic named like a new subject becomes the subject, and its sub-subjects go under it
        assertEquals("- seeded", place(informationTechnology));
        assertEquals(informationTechnology, number("SELECT parent_id FROM {s}.topics WHERE name = 'Linux'"));
        // a typed subject named like a new sub-subject moves under its subject, and brings its topic
        assertEquals("Information Technology seeded", place(cloudComputing));
        assertEquals("Cloud Computing ai", place(awsBasics));
        // the schema doesn't re-place ordinary typed topics; the re-review does that
        assertEquals("Business ai", place(cissp));
    }

    @Test
    void theNextTypedTopicGetsAFreeIdBelowTheSeeds() throws Exception {
        SchemaTest.runSchemaFile(oldDatabase);
        long next = number("INSERT INTO {s}.topics (name, search_query, source) VALUES ('Comets', 'comets', 'ai') RETURNING id");
        assertEquals(cissp + 1, next);
        assertTrue(next < 1000000);
    }

    @Test
    void upgradingTwiceChangesNothing() throws Exception {
        SchemaTest.runSchemaFile(oldDatabase);
        String once = snapshot();
        long counter = number("SELECT last_value FROM {s}.topics_id_seq");
        SchemaTest.runSchemaFile(oldDatabase);
        assertEquals(once, snapshot());
        assertEquals(counter, number("SELECT last_value FROM {s}.topics_id_seq"));
    }
}
