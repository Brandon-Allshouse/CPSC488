package edu.cpsc488.brainfeed.db;

import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.io.IOException;
import java.io.InputStream;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R__schema.sql is the only schema file and Flyway re-runs it on databases that already have
 * tables and data, so it must stay the only file and be safe to run twice.
 */
class SchemaTest {

    static final String FILE = "db/migration/R__schema.sql";

    // Everything about the schema that a careless rerun could change, in a stable order.
    private static final String SCHEMA_SNAPSHOT = """
            SELECT string_agg(line, E'\\n' ORDER BY line) FROM (
                SELECT 'column ' || table_name || '.' || column_name || ' ' || data_type || ' '
                       || is_nullable || ' ' || coalesce(column_default, '') AS line
                FROM information_schema.columns WHERE table_schema = 'public'
                UNION ALL
                SELECT 'constraint ' || conrelid::regclass || ' ' || conname || ' ' || pg_get_constraintdef(oid)
                FROM pg_constraint WHERE connamespace = 'public'::regnamespace
                UNION ALL
                SELECT 'index ' || indexdef FROM pg_indexes WHERE schemaname = 'public'
            ) everything
            """;

    @Test
    void thereIsOnlyOneSchemaFile() throws IOException, URISyntaxException {
        URL folder = getClass().getClassLoader().getResource("db/migration");
        assertNotNull(folder);
        try (Stream<Path> files = Files.list(Path.of(folder.toURI()))) {
            // Add schema changes to R__schema.sql instead of a new migration file (see its header).
            assertEquals(List.of("R__schema.sql"), files.map(p -> p.getFileName().toString()).sorted().toList());
        }
    }

    @Test
    void runningTheSchemaAgainChangesNothing() throws Exception {
        TestDatabase.reset();
        TestDatabase.addUser("testuser");
        TestDatabase.exec("INSERT INTO topics (name, search_query, source) VALUES ('Black Holes', 'black holes explained', 'ai')");
        String schemaBefore = TestDatabase.text(SCHEMA_SNAPSHOT);
        long topicsBefore = TestDatabase.number("SELECT count(*) FROM topics");
        long counterBefore = TestDatabase.number("SELECT last_value FROM topics_id_seq");

        runSchemaFile();

        assertEquals(schemaBefore, TestDatabase.text(SCHEMA_SNAPSHOT));
        assertEquals(topicsBefore, TestDatabase.number("SELECT count(*) FROM topics"), "seeds weren't added twice");
        assertEquals(counterBefore, TestDatabase.number("SELECT last_value FROM topics_id_seq"));
        assertEquals(1, TestDatabase.number("SELECT count(*) FROM users WHERE username = 'testuser'"));
        assertEquals(1, TestDatabase.number("SELECT count(*) FROM topics WHERE name = 'Black Holes'"));
    }

    @Test
    void theSeededCatalogIsComplete() {
        // the first catalog: 20 subjects, 100 sub-subjects and Explore, ids 1 to 121
        assertEquals(121, TestDatabase.number("SELECT count(*) FROM topics WHERE source = 'seeded' AND id <= 121"));
        assertEquals(20, TestDatabase.number("SELECT count(*) FROM topics WHERE source = 'seeded' AND parent_id IS NULL AND id <= 20"));
        // the later ones, from 1,000,001 up, so they can't take an id a typed topic already has
        assertEquals(17, TestDatabase.number("SELECT count(*) FROM topics WHERE source = 'seeded' AND id > 1000000"));
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM topics WHERE source = 'seeded' AND id BETWEEN 122 AND 1000000"));
        assertEquals(1000017, TestDatabase.number("SELECT max(id) FROM topics WHERE source = 'seeded'"));
    }

    @Test
    void theNewSubjectsExistWithTheRightParents() {
        assertEquals(3, TestDatabase.number("SELECT count(*) FROM topics WHERE parent_id IS NULL AND source = 'seeded' "
                + "AND name IN ('Cybersecurity', 'Information Technology', 'AI and Data Science')"));
        // Cybersecurity is the old Programming sub-subject, promoted, so its id and followers stay
        assertEquals(37, TestDatabase.topicId("Cybersecurity"));
        assertEquals("Network Security,Cryptography,Ethical Hacking,Incident Response,Cloud Security,"
                + "Governance Risk and Compliance,Security Certifications", children("Cybersecurity"));
        assertEquals("Computer Networking,Linux,IT Support,Cloud Computing,DevOps", children("Information Technology"));
        // Machine Learning moved over from Programming and keeps its id
        assertEquals("Machine Learning,Data Analysis,Deep Learning,Generative AI", children("AI and Data Science"));
        assertEquals(38, TestDatabase.topicId("Machine Learning"));
        assertEquals("Python,JavaScript,Java,Web Development,Data Structures and Algorithms,Databases",
                children("Programming"));
    }

    @Test
    void nothingIsMoreThanThreeLevelsDeep() {
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM topics t JOIN topics p ON p.id = t.parent_id "
                + "JOIN topics g ON g.id = p.parent_id WHERE g.parent_id IS NOT NULL"));
    }

    @Test
    void theIdCounterStaysBelowTheNewSeeds() {
        assertEquals(999999, TestDatabase.number("SELECT max_value FROM pg_sequences WHERE sequencename = 'topics_id_seq'"));
        assertTrue(TestDatabase.number("SELECT last_value FROM topics_id_seq") < 1000000);
    }

    private static String children(String subject) {
        return TestDatabase.text("SELECT string_agg(t.name, ',' ORDER BY t.id) FROM topics t JOIN topics s ON s.id = t.parent_id "
                + "WHERE s.name = ? AND t.source = 'seeded'", subject);
    }

    private static void runSchemaFile() throws IOException, SQLException {
        runSchemaFile(TestDatabase.get());
    }

    /** Runs R__schema.sql on this database (or schema, see DatabaseMigrationTest) the way Flyway would. */
    static void runSchemaFile(DataSource dataSource) throws IOException, SQLException {
        String sql;
        try (InputStream in = SchemaTest.class.getClassLoader().getResourceAsStream(FILE)) {
            assertNotNull(in);
            sql = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }
}
