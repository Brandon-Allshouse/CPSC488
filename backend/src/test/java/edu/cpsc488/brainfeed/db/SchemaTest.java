package edu.cpsc488.brainfeed.db;

import org.junit.jupiter.api.Test;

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
        // 20 subjects, 100 sub-subjects and Explore, with the ids every database shares
        assertEquals(121, TestDatabase.number("SELECT count(*) FROM topics WHERE source = 'seeded'"));
        assertEquals(121, TestDatabase.number("SELECT max(id) FROM topics WHERE source = 'seeded'"));
        assertEquals(20, TestDatabase.number("SELECT count(*) FROM topics WHERE source = 'seeded' AND parent_id IS NULL AND id <= 20"));
    }

    private static void runSchemaFile() throws IOException, SQLException {
        String sql;
        try (InputStream in = SchemaTest.class.getClassLoader().getResourceAsStream(FILE)) {
            assertNotNull(in);
            sql = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        try (Connection connection = TestDatabase.get().getConnection();
             Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }
}
