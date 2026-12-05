package edu.cpsc488.brainfeed.reading;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * Reads and writes the {@code topic_readings} table: Quick reads, one per topic and source
 * (Wikipedia, Wikibooks, Wikiversity, arXiv; see {@link Source}).
 */
public class ReadingRepository {

    // The catch-all subject for typed topics that fit nowhere else (SubjectGuesser.FALLBACK). It
    // isn't a topic anyone studies, so it gets no reading, and it isn't added to a sub-topic's
    // Wikipedia search either ("Cooking Explore" would only confuse the search).
    static final String CATCH_ALL_SUBJECT = "Explore";

    // What every public read of a reading checks: found, not hidden (the row or the whole topic),
    // and the topic is listed (typed topics wait for their AI review).
    private static final String SHOWN = "r.title IS NOT NULL AND NOT r.hidden AND NOT t.reading_hidden AND t.listed";

    /**
     * A topic to look up: its name, its subject's name for a sub-topic (otherwise null), the
     * Wikipedia article title set for it in R__schema.sql (null to look it up by name), and the
     * titles of the Wikipedia articles already found for it and for its subject (null if none).
     * The other wikis use those found titles to know what a topic is called in full ("Math" is
     * "Mathematics", "Space" is "Outer space").
     */
    public record DueTopic(int id, String name, String subjectName, String wikipediaTitle, String foundTitle,
                           String subjectTitle) {

        /** A topic with no Wikipedia titles found yet, as tests mostly need. */
        public DueTopic(int id, String name, String subjectName, String wikipediaTitle) {
            this(id, name, subjectName, wikipediaTitle, null, null);
        }
    }

    /**
     * What the feed shows. id is the row's own id (topic_readings.id), which stays the same across
     * refreshes. url is always built from the source's fixed site and a checked id (Source.link).
     * title and extract are untrusted plain text.
     */
    public record Reading(long id, int topicId, String topicName, String source, String sourceName, String title,
                          String extract, String url, String license, String licenseUrl) {
    }

    private final DataSource dataSource;

    /** Wired up in App. */
    public ReadingRepository(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    /**
     * Topics whose reading from {@code source} should be looked up next: ones an admin asked to
     * refresh first, then never looked up, then the ones people picked, then the oldest. A found
     * read is refreshed after {@code foundMaxAge} (pages change), a miss is retried after
     * {@code missingMaxAge} (one may have been written since). Typed topics wait until the AI
     * review has passed them (or an admin approved one it held), so we never look up a topic the
     * review is about to remove as harmful. A row saved by an older version of the source's
     * picker ({@link Source#pickerVersion}) is due straight away, right after admin refreshes and
     * before never-looked-up topics, since it may be showing a page the old rules got wrong; so a
     * better picker replaces the old picks within a run or two instead of 30 days.
     */
    List<DueTopic> due(Source source, Duration foundMaxAge, Duration missingMaxAge, int limit) {
        String sql = """
                SELECT t.id, t.name, CASE WHEN p.name = ? THEN NULL ELSE p.name END AS subject,
                       t.wikipedia_title, w.title AS found_title,
                       CASE WHEN p.name = ? THEN NULL ELSE coalesce(p.wikipedia_title, pw.title) END AS subject_title
                FROM topics t
                LEFT JOIN topics p ON p.id = t.parent_id
                LEFT JOIN topic_readings r ON r.topic_id = t.id AND r.source = ?
                LEFT JOIN topic_readings w ON w.topic_id = t.id AND w.source = 'wikipedia'
                LEFT JOIN topic_readings pw ON pw.topic_id = p.id AND pw.source = 'wikipedia'
                WHERE t.name <> ?
                  AND t.listed
                  AND (r.topic_id IS NULL OR r.refresh_requested
                       OR coalesce(r.picker_version, 1) < ?
                       OR (r.title IS NOT NULL AND r.fetched_at < now() - make_interval(secs => ?))
                       OR (r.title IS NULL AND r.fetched_at < now() - make_interval(secs => ?)))
                ORDER BY r.refresh_requested IS NOT TRUE,
                         NOT (r.topic_id IS NOT NULL AND coalesce(r.picker_version, 1) < ?),
                         r.topic_id IS NOT NULL,
                         EXISTS (SELECT 1 FROM user_interests ui WHERE ui.topic_id = t.id) DESC,
                         r.fetched_at NULLS FIRST, t.id
                LIMIT ?
                """;
        List<DueTopic> due = new ArrayList<>();
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, CATCH_ALL_SUBJECT);
            ps.setString(2, CATCH_ALL_SUBJECT);
            ps.setString(3, source.id());
            ps.setString(4, CATCH_ALL_SUBJECT);
            ps.setInt(5, source.pickerVersion());
            ps.setLong(6, foundMaxAge.toSeconds());
            ps.setLong(7, missingMaxAge.toSeconds());
            ps.setInt(8, source.pickerVersion());
            ps.setInt(9, limit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    due.add(new DueTopic(rs.getInt("id"), rs.getString("name"), rs.getString("subject"),
                            rs.getString("wikipedia_title"), rs.getString("found_title"), rs.getString("subject_title")));
                }
            }
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
        return due;
    }

    /**
     * Stores what a source found for a topic (or, with null, that nothing fits), and clears an
     * admin's refresh request. The row is updated in place, so its id and an admin's hide stay.
     */
    void save(int topicId, Source source, ReadingSource.Found found) {
        // The SELECT ... WHERE EXISTS skips a topic that was deleted while we were asking the
        // source (the AI review or an admin removing it), instead of failing on the foreign key.
        String sql = """
                INSERT INTO topic_readings (topic_id, source, page_id, item_key, title, extract, fetched_at, picker_version)
                SELECT ?, ?, ?, ?, ?, ?, now(), ? WHERE EXISTS (SELECT 1 FROM topics WHERE id = ?)
                ON CONFLICT (topic_id, source) DO UPDATE
                SET page_id = EXCLUDED.page_id, item_key = EXCLUDED.item_key, title = EXCLUDED.title,
                    extract = EXCLUDED.extract, fetched_at = EXCLUDED.fetched_at, refresh_requested = false,
                    picker_version = EXCLUDED.picker_version
                """;
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, topicId);
            ps.setString(2, source.id());
            if (found == null) {
                ps.setNull(3, Types.BIGINT);
                ps.setNull(4, Types.VARCHAR);
                ps.setNull(5, Types.VARCHAR);
                ps.setNull(6, Types.VARCHAR);
            } else {
                if (found.key() == null) {
                    ps.setLong(3, found.pageId());
                } else {
                    ps.setNull(3, Types.BIGINT);
                }
                ps.setString(4, found.key());
                ps.setString(5, found.title());
                ps.setString(6, found.extract());
            }
            ps.setInt(7, source.pickerVersion());
            ps.setInt(8, topicId);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * Pushes a topic's next lookup from this source back as if it was just looked up, after a
     * lookup that failed with a bug. A topic with no row gets a miss; one with a reading keeps it,
     * so a refresh that breaks can't wipe a good reading. Clears an admin's refresh request and
     * marks the current picker version too, or the topic would be first in line again every run.
     */
    void markTried(int topicId, Source source) {
        String sql = """
                INSERT INTO topic_readings (topic_id, source, fetched_at, picker_version)
                SELECT ?, ?, now(), ? WHERE EXISTS (SELECT 1 FROM topics WHERE id = ?)
                ON CONFLICT (topic_id, source) DO UPDATE
                SET fetched_at = now(), refresh_requested = false, picker_version = EXCLUDED.picker_version
                """;
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, topicId);
            ps.setString(2, source.id());
            ps.setInt(3, source.pickerVersion());
            ps.setInt(4, topicId);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * Readings for these topics and everything under them (the same topics the feed shows), in a
     * shuffled order fixed by {@code seed} that takes turns between sources, so the first few
     * come from different places rather than all from Wikipedia. Two topics that found the same
     * page (Algebra and Algebra 2, say) show it once.
     */
    public List<Reading> forTopics(Collection<Integer> topicIds, long seed, int limit) {
        String sql = """
                SELECT id, topic_id, topic_name, source, page_id, item_key, title, extract FROM (
                    SELECT *, row_number() OVER (PARTITION BY source
                                                 ORDER BY hashtextextended(id::text, ?) DESC, id) AS turn
                    FROM (
                        SELECT DISTINCT ON (r.source, r.page_id, r.item_key)
                               r.id, r.topic_id, t.name AS topic_name, r.source, r.page_id, r.item_key,
                               r.title, r.extract
                        FROM topic_readings r
                        JOIN topics t ON t.id = r.topic_id
                        WHERE %s
                          AND t.id IN (SELECT t2.id FROM topics t2 LEFT JOIN topics p ON p.id = t2.parent_id
                                       WHERE t2.id = ANY (?) OR t2.parent_id = ANY (?) OR p.parent_id = ANY (?))
                        ORDER BY r.source, r.page_id, r.item_key, r.topic_id
                    ) AS distinct_readings
                ) AS readings
                ORDER BY turn, hashtextextended(source, ?), id
                LIMIT ?
                """.formatted(SHOWN);
        List<Reading> readings = new ArrayList<>();
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            var ids = conn.createArrayOf("integer", topicIds.toArray());
            ps.setLong(1, seed);
            ps.setArray(2, ids);
            ps.setArray(3, ids);
            ps.setArray(4, ids);
            ps.setLong(5, seed);
            ps.setInt(6, limit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    toReading(rs).ifPresent(readings::add);
                }
            }
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
        return readings;
    }

    /**
     * One reading by its id, if it's one the feed would show (found, not hidden, on a listed
     * topic). For features that build on a reading someone saw, so guessing ids never reaches a
     * hidden reading or one on a topic still waiting for its AI review.
     */
    public Optional<Reading> byId(long id) {
        String sql = """
                SELECT r.id, r.topic_id, t.name AS topic_name, r.source, r.page_id, r.item_key, r.title, r.extract
                FROM topic_readings r JOIN topics t ON t.id = r.topic_id
                WHERE r.id = ? AND %s
                """.formatted(SHOWN);
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? toReading(rs) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    // A row as a Reading, or empty if its source or id isn't one we can link (a row the CHECKs
    // let through but the code can't vouch for isn't shown).
    private static Optional<Reading> toReading(ResultSet rs) throws SQLException {
        Optional<Source> found = Source.fromId(rs.getString("source"));
        if (found.isEmpty()) {
            return Optional.empty();
        }
        Source source = found.get();
        long pageId = rs.getLong("page_id");
        String url = source.link(rs.wasNull() ? null : pageId, rs.getString("item_key"));
        if (url == null) {
            return Optional.empty();
        }
        return Optional.of(new Reading(rs.getLong("id"), rs.getInt("topic_id"), rs.getString("topic_name"),
                source.id(), source.displayName(), rs.getString("title"), rs.getString("extract"), url,
                source.license().label(), source.license().url()));
    }
}
