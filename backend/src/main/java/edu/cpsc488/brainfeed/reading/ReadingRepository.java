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
 * (Wikipedia, Wikibooks, Wikiversity, arXiv, OpenAlex; see {@link Source}).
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
     * title, extract and authors are untrusted plain text. image is the wiki page's picture from
     * Wikimedia Commons with its credit, or null. authors and year are set for OpenAlex works
     * (null otherwise), whose license is the work's own.
     */
    public record Reading(long id, int topicId, String topicName, String source, String sourceName, String title,
                          String extract, String url, String license, String licenseUrl, WikiImage image,
                          String authors, Integer year) {
    }

    /**
     * True when an admin hid the row's picture file (blocked_commons_files). {@link #image} reads it,
     * so a picture saved before the block, or while it was being made, still isn't shown. Every
     * query that calls {@link #image} selects it (r is topic_readings).
     */
    public static final String IMAGE_BLOCKED =
            "EXISTS (SELECT 1 FROM blocked_commons_files b WHERE b.file_name = r.image_file) AS image_blocked";

    // The columns toReading needs, in every query that builds a Reading (r is topic_readings).
    static final String READING_COLUMNS = """
            r.id, r.topic_id, r.source, r.page_id, r.item_key, r.title, r.extract, r.item_license, r.authors,
            r.published_year, r.image_url, r.image_width, r.image_height, r.image_license, r.image_artist, r.image_file,
            """ + IMAGE_BLOCKED;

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
     * A picture whose Commons file an admin hid is left off; the read itself is still saved.
     */
    void save(int topicId, Source source, ReadingSource.Found found) {
        // The SELECT ... WHERE EXISTS skips a topic that was deleted while we were asking the
        // source (the AI review or an admin removing it), instead of failing on the foreign key.
        String sql = """
                INSERT INTO topic_readings (topic_id, source, page_id, item_key, title, extract, fetched_at, picker_version,
                                            item_license, authors, published_year, image_url, image_width, image_height,
                                            image_license, image_artist, image_file)
                SELECT ?, ?, ?, ?, ?, ?, now(), ?, ?, ?, ?, ?, ?, ?, ?, ?, ? WHERE EXISTS (SELECT 1 FROM topics WHERE id = ?)
                ON CONFLICT (topic_id, source) DO UPDATE
                SET page_id = EXCLUDED.page_id, item_key = EXCLUDED.item_key, title = EXCLUDED.title,
                    extract = EXCLUDED.extract, fetched_at = EXCLUDED.fetched_at, refresh_requested = false,
                    picker_version = EXCLUDED.picker_version, item_license = EXCLUDED.item_license,
                    authors = EXCLUDED.authors, published_year = EXCLUDED.published_year,
                    image_url = EXCLUDED.image_url, image_width = EXCLUDED.image_width,
                    image_height = EXCLUDED.image_height, image_license = EXCLUDED.image_license,
                    image_artist = EXCLUDED.image_artist, image_file = EXCLUDED.image_file
                """;
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            if (found != null && found.image() != null && blocked(conn, found.image().file())) {
                found = found.withImage(null);
            }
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
            ps.setString(8, found == null ? null : found.license());
            ps.setString(9, found == null ? null : found.authors());
            if (found == null || found.year() == null) {
                ps.setNull(10, Types.SMALLINT);
            } else {
                ps.setInt(10, found.year());
            }
            WikiImage image = found == null ? null : found.image();
            ps.setString(11, image == null ? null : image.url());
            if (image == null) {
                ps.setNull(12, Types.SMALLINT);
                ps.setNull(13, Types.SMALLINT);
            } else {
                ps.setInt(12, image.width());
                ps.setInt(13, image.height());
            }
            ps.setString(14, image == null ? null : image.license());
            ps.setString(15, image == null ? null : image.artist());
            ps.setString(16, image == null ? null : image.file());
            ps.setInt(17, topicId);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    /** True when an admin hid this Commons file (blocked_commons_files). */
    private static boolean blocked(Connection conn, String file) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("SELECT 1 FROM blocked_commons_files WHERE file_name = ?")) {
            ps.setString(1, file);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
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
                SELECT r.* FROM (
                    SELECT *, row_number() OVER (PARTITION BY source
                                                 ORDER BY hashtextextended(id::text, ?) DESC, id) AS turn
                    FROM (
                        SELECT DISTINCT ON (r.source, r.page_id, r.item_key)
                               %s, t.name AS topic_name
                        FROM topic_readings r
                        JOIN topics t ON t.id = r.topic_id
                        WHERE %s
                          AND t.id IN (SELECT t2.id FROM topics t2 LEFT JOIN topics p ON p.id = t2.parent_id
                                       WHERE t2.id = ANY (?) OR t2.parent_id = ANY (?) OR p.parent_id = ANY (?))
                        ORDER BY r.source, r.page_id, r.item_key, r.topic_id
                    ) AS distinct_readings
                ) AS r
                ORDER BY turn, hashtextextended(source, ?), id
                LIMIT ?
                """.formatted(READING_COLUMNS, SHOWN);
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
                SELECT %s, t.name AS topic_name
                FROM topic_readings r JOIN topics t ON t.id = r.topic_id
                WHERE r.id = ? AND %s
                """.formatted(READING_COLUMNS, SHOWN);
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

    // A row as a Reading, or empty if its source, id or license isn't one we can vouch for (a row
    // the CHECKs let through but the code can't vouch for isn't shown).
    private static Optional<Reading> toReading(ResultSet rs) throws SQLException {
        Optional<Source> found = Source.fromId(rs.getString("source"));
        if (found.isEmpty()) {
            return Optional.empty();
        }
        Source source = found.get();
        long pageId = rs.getLong("page_id");
        String url = source.link(rs.wasNull() ? null : pageId, rs.getString("item_key"));
        Optional<Source.License> license = source.licenseFor(rs.getString("item_license"));
        if (url == null || license.isEmpty()) {
            return Optional.empty();
        }
        int year = rs.getInt("published_year");
        Integer published = rs.wasNull() ? null : year;
        return Optional.of(new Reading(rs.getLong("id"), rs.getInt("topic_id"), rs.getString("topic_name"),
                source.id(), source.displayName(), rs.getString("title"), rs.getString("extract"), url,
                license.get().label(), license.get().url(), image(rs), rs.getString("authors"), published));
    }

    /**
     * The row's picture, checked again on the way out (WikiImage.of), or null if it has none, it
     * doesn't pass, or an admin hid its file. Reads the image_* columns of {@link #READING_COLUMNS}
     * and {@link #IMAGE_BLOCKED}.
     */
    public static WikiImage image(ResultSet rs) throws SQLException {
        String url = rs.getString("image_url");
        if (url == null || rs.getBoolean("image_blocked")) {
            return null;
        }
        return WikiImage.of(url, rs.getInt("image_width"), rs.getInt("image_height"), rs.getString("image_license"),
                rs.getString("image_artist"), rs.getString("image_file"));
    }
}
