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

/** Reads and writes the {@code topic_readings} table (Quick reads from Wikipedia). */
public class ReadingRepository {

    // The catch-all subject for typed topics that fit nowhere else (SubjectGuesser.FALLBACK). It
    // isn't a topic anyone studies, so it gets no reading, and it isn't added to a sub-topic's
    // Wikipedia search either ("Cooking Explore" would only confuse the search).
    static final String CATCH_ALL_SUBJECT = "Explore";

    /**
     * A topic to look up: its name, its subject's name for a sub-topic (otherwise null), and the
     * article title set for it in R__schema.sql (null to look it up by name).
     */
    record DueTopic(int id, String name, String subjectName, String wikipediaTitle) {
    }

    /** What the feed shows. url is always a link to the article on en.wikipedia.org. */
    public record Reading(int topicId, String topicName, String title, String extract, String url) {
    }

    private final DataSource dataSource;

    /** Wired up in App. */
    public ReadingRepository(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    /**
     * Topics whose reading should be looked up next: ones an admin asked to refresh first, then
     * never looked up, then the ones people picked, then the oldest. A found article is refreshed after {@code foundMaxAge} (articles
     * change), a miss is retried after {@code missingMaxAge} (one may have been written since).
     * Typed topics wait until the AI review has passed them, so we never look up a topic the
     * review is about to remove as harmful.
     */
    List<DueTopic> due(Duration foundMaxAge, Duration missingMaxAge, int limit) {
        String sql = """
                SELECT t.id, t.name, CASE WHEN p.name = ? THEN NULL ELSE p.name END AS subject,
                       t.wikipedia_title
                FROM topics t
                LEFT JOIN topics p ON p.id = t.parent_id
                LEFT JOIN topic_readings r ON r.topic_id = t.id
                WHERE t.name <> ?
                  AND (t.source = 'seeded' OR t.reviewed_at IS NOT NULL)
                  AND (r.topic_id IS NULL OR r.refresh_requested
                       OR (r.page_id IS NOT NULL AND r.fetched_at < now() - make_interval(secs => ?))
                       OR (r.page_id IS NULL AND r.fetched_at < now() - make_interval(secs => ?)))
                ORDER BY r.refresh_requested IS NOT TRUE, r.topic_id IS NOT NULL,
                         EXISTS (SELECT 1 FROM user_interests ui WHERE ui.topic_id = t.id) DESC,
                         r.fetched_at NULLS FIRST, t.id
                LIMIT ?
                """;
        List<DueTopic> due = new ArrayList<>();
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, CATCH_ALL_SUBJECT);
            ps.setString(2, CATCH_ALL_SUBJECT);
            ps.setLong(3, foundMaxAge.toSeconds());
            ps.setLong(4, missingMaxAge.toSeconds());
            ps.setInt(5, limit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    due.add(new DueTopic(rs.getInt("id"), rs.getString("name"), rs.getString("subject"),
                            rs.getString("wikipedia_title")));
                }
            }
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
        return due;
    }

    /**
     * Stores what was found for a topic (or, with a null article, that nothing fits), and clears an
     * admin's refresh request. A hidden topic stays hidden: that flag is on the topic.
     */
    void save(int topicId, WikipediaClient.Article article) {
        // The SELECT ... WHERE EXISTS skips a topic that was deleted while we were asking Wikipedia
        // (the AI review or an admin removing it), instead of failing on the foreign key.
        String sql = """
                INSERT INTO topic_readings (topic_id, page_id, title, extract, fetched_at)
                SELECT ?, ?, ?, ?, now() WHERE EXISTS (SELECT 1 FROM topics WHERE id = ?)
                ON CONFLICT (topic_id) DO UPDATE
                SET page_id = EXCLUDED.page_id, title = EXCLUDED.title, extract = EXCLUDED.extract,
                    fetched_at = EXCLUDED.fetched_at, refresh_requested = false
                """;
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, topicId);
            if (article == null) {
                ps.setNull(2, Types.BIGINT);
                ps.setNull(3, Types.VARCHAR);
                ps.setNull(4, Types.VARCHAR);
            } else {
                ps.setLong(2, article.pageId());
                ps.setString(3, article.title());
                ps.setString(4, article.extract());
            }
            ps.setInt(5, topicId);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * Pushes a topic's next lookup back as if it was just looked up, after a lookup that failed
     * with a bug. A topic with no row gets a miss; one with a reading keeps it, so a refresh that
     * breaks can't wipe a good reading. Clears an admin's refresh request too, or the topic would
     * be first in line again every run.
     */
    void markTried(int topicId) {
        String sql = """
                INSERT INTO topic_readings (topic_id, fetched_at)
                SELECT ?, now() WHERE EXISTS (SELECT 1 FROM topics WHERE id = ?)
                ON CONFLICT (topic_id) DO UPDATE SET fetched_at = now(), refresh_requested = false
                """;
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, topicId);
            ps.setInt(2, topicId);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * Readings for these topics and everything under them (the same topics the feed shows), in a
     * shuffled order fixed by {@code seed}. Two topics that found the same article (Algebra and
     * Algebra 2, say) show it once. Typed topics still waiting for their AI review are left out, and
     * so are topics whose reading an admin hid.
     */
    public List<Reading> forTopics(Collection<Integer> topicIds, long seed, int limit) {
        String sql = """
                SELECT topic_id, topic_name, page_id, title, extract FROM (
                    SELECT DISTINCT ON (r.page_id) r.topic_id, t.name AS topic_name, r.page_id, r.title, r.extract
                    FROM topic_readings r
                    JOIN topics t ON t.id = r.topic_id
                    WHERE r.page_id IS NOT NULL AND NOT t.reading_hidden
                      AND (t.source = 'seeded' OR t.reviewed_at IS NOT NULL)
                      AND t.id IN (SELECT t2.id FROM topics t2 LEFT JOIN topics p ON p.id = t2.parent_id
                                   WHERE t2.id = ANY (?) OR t2.parent_id = ANY (?) OR p.parent_id = ANY (?))
                    ORDER BY r.page_id, r.topic_id
                ) AS readings
                ORDER BY hashtextextended(topic_id::text, ?) DESC, topic_id
                LIMIT ?
                """;
        List<Reading> readings = new ArrayList<>();
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            var ids = conn.createArrayOf("integer", topicIds.toArray());
            ps.setArray(1, ids);
            ps.setArray(2, ids);
            ps.setArray(3, ids);
            ps.setLong(4, seed);
            ps.setInt(5, limit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    readings.add(new Reading(rs.getInt("topic_id"), rs.getString("topic_name"),
                            rs.getString("title"), rs.getString("extract"), articleUrl(rs.getLong("page_id"))));
                }
            }
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
        return readings;
    }

    /** The article's link, made from its numeric page id, so it can only ever point at Wikipedia. */
    public static String articleUrl(long pageId) {
        return "https://en.wikipedia.org/?curid=" + pageId;
    }
}
