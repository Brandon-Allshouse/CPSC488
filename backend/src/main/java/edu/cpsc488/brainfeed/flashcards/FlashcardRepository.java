package edu.cpsc488.brainfeed.flashcards;

import edu.cpsc488.brainfeed.ClientIp;
import edu.cpsc488.brainfeed.db.Database;
import edu.cpsc488.brainfeed.reading.ReadingRepository;
import edu.cpsc488.brainfeed.reading.Source;
import edu.cpsc488.brainfeed.reading.WikiImage;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Reads and writes the shared flashcard sets ({@code flashcard_sets} and {@code flashcards} in
 * R__schema.sql): one set per Quick read, written in the background by {@link FlashcardWriter} and
 * shown in the feed's Flashcards cards. Users' own decks are in {@link DeckRepository}.
 *
 * <p>Only readings the feed would show count, by the same rule as ReadingRepository: something
 * was found, neither the reading nor its topic is hidden, and the topic is listed (a typed topic's
 * AI review has passed). A set only counts while its title matches its reading's: a refresh that
 * put another page or paper in the row makes it stale, so it's not shown and gets rewritten.
 */
public class FlashcardRepository {

    // admin_actions.target is at most 100 characters
    static final int MAX_TARGET = 100;
    // The same visibility rule as ReadingRepository.SHOWN (r is the reading, t its topic).
    private static final String SHOWN = "r.title IS NOT NULL AND NOT r.hidden AND NOT t.reading_hidden AND t.listed";
    // The topics a feed is built from, plus their sub-topics and theirs, like /api/readings. Three
    // copies of the id array go in as parameters.
    private static final String IN_TOPICS = """
            t.id IN (SELECT t2.id FROM topics t2 LEFT JOIN topics p ON p.id = t2.parent_id
                     WHERE t2.id = ANY (?) OR t2.parent_id = ANY (?) OR p.parent_id = ANY (?))""";

    /** One saved card. id is what users add to their deck. */
    public record SavedCard(long id, String front, String back) {
    }

    /** A saved set: the reading it was written from and its title then. */
    public record SavedSet(long id, long readingId, String title, List<SavedCard> cards) {
    }

    /** A Quick read that needs a set: what the prompt reads, plus its title to save with the set. */
    record ReadingToWrite(long readingId, String title, String topic, String text, String sourceName) {
    }

    /**
     * One card for the feed, with where it came from so the page can credit the source like a
     * Quick read, and that reading's picture (or null). Every text field is untrusted (LLM or the
     * source site): plain text only.
     */
    public record FeedCard(long id, String front, String back, int topicId, String topicName, String source,
                           String sourceName, String license, String licenseUrl, String title, String url,
                           WikiImage image) {
    }

    /** A set as admins see it, cards included, so they can judge it before rewriting it. */
    public record AdminSet(long id, long readingId, String title, String topic, String sourceName, String model,
                           OffsetDateTime createdAt, int savedBy, List<SavedCard> cards) {
    }

    private final DataSource dataSource;

    /** Wired up in App. */
    public FlashcardRepository(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    /** The saved set for a reading, current or stale, cards in order. Empty if none was written. */
    Optional<SavedSet> find(long readingId) {
        String sql = """
                SELECT s.id, s.title, f.id AS card_id, f.front, f.back
                FROM flashcard_sets s JOIN flashcards f ON f.set_id = s.id
                WHERE s.reading_id = ?
                ORDER BY f.position
                """;
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, readingId);
            try (ResultSet rs = ps.executeQuery()) {
                long setId = 0;
                String title = null;
                List<SavedCard> cards = new ArrayList<>();
                while (rs.next()) {
                    setId = rs.getLong("id");
                    title = rs.getString("title");
                    cards.add(new SavedCard(rs.getLong("card_id"), rs.getString("front"), rs.getString("back")));
                }
                return title == null ? Optional.empty() : Optional.of(new SavedSet(setId, readingId, title, List.copyOf(cards)));
            }
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * Shown readings with no set, or a stale one, for the writer: readings of topics someone
     * picked first (the topic, its subject or that one's subject), then the rest, oldest reading
     * first. A reading of a source the code doesn't know is skipped.
     */
    List<ReadingToWrite> due(int limit) {
        String sql = """
                SELECT r.id, r.title, t.name, r.extract, r.source
                FROM topic_readings r
                JOIN topics t ON t.id = r.topic_id
                LEFT JOIN topics p ON p.id = t.parent_id
                LEFT JOIN flashcard_sets s ON s.reading_id = r.id
                WHERE %s AND (s.id IS NULL OR s.title <> r.title)
                ORDER BY EXISTS (SELECT 1 FROM user_interests ui
                                 WHERE ui.topic_id IN (t.id, t.parent_id, p.parent_id)) DESC, r.id
                LIMIT ?
                """.formatted(SHOWN);
        List<ReadingToWrite> due = new ArrayList<>();
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, limit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Optional<Source> source = Source.fromId(rs.getString("source"));
                    if (source.isPresent()) {
                        due.add(new ReadingToWrite(rs.getLong("id"), rs.getString("title"), rs.getString("name"),
                                rs.getString("extract"), source.get().displayName()));
                    }
                }
            }
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
        return due;
    }

    /**
     * Saves a set for a reading in one transaction, replacing a stale one. Saves nothing (and
     * returns false) if the reading is gone or no longer has {@code title} (it was refreshed while
     * the model was writing), or already has a current set.
     */
    boolean save(long readingId, String title, List<FlashcardParser.Card> cards, String model) {
        return Database.inTransaction(dataSource, conn -> {
            // A stale set goes first, with everyone's saved copies: they were about the old item.
            try (PreparedStatement ps = conn.prepareStatement(
                    "DELETE FROM flashcard_sets WHERE reading_id = ? AND title <> ?")) {
                ps.setLong(1, readingId);
                ps.setString(2, title);
                ps.executeUpdate();
            }
            long setId;
            try (PreparedStatement ps = conn.prepareStatement("""
                    INSERT INTO flashcard_sets (reading_id, title, model)
                    SELECT id, ?, ? FROM topic_readings WHERE id = ? AND title = ?
                    ON CONFLICT (reading_id) DO NOTHING RETURNING id
                    """)) {
                ps.setString(1, title);
                ps.setString(2, model);
                ps.setLong(3, readingId);
                ps.setString(4, title);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        return false;
                    }
                    setId = rs.getLong(1);
                }
            }
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO flashcards (set_id, position, front, back) VALUES (?, ?, ?, ?)")) {
                for (int i = 0; i < cards.size(); i++) {
                    ps.setLong(1, setId);
                    ps.setInt(2, i);
                    ps.setString(3, cards.get(i).front());
                    ps.setString(4, cards.get(i).back());
                    ps.addBatch();
                }
                ps.executeBatch();
            }
            return true;
        });
    }

    /** How many sets were written in the last 24 hours, for the daily limit. */
    int writtenInLastDay() {
        String sql = "SELECT count(*) FROM flashcard_sets WHERE created_at > now() - interval '1 day'";
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            rs.next();
            return rs.getInt(1);
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * Cards for the feed from these topics and everything under them (the same topics the feed and
     * its Quick reads come from), only from current sets of shown readings. Shuffled in an order
     * fixed by {@code seed}, so the same seed pages through the same order; each card is listed
     * once, so a page never repeats one.
     */
    public List<FeedCard> forTopics(Collection<Integer> topicIds, long seed, int limit, int offset) {
        String sql = """
                SELECT f.id, f.front, f.back, t.id AS topic_id, t.name AS topic_name, r.source, r.page_id,
                       r.item_key, r.title, r.item_license, r.image_url, r.image_width, r.image_height,
                       r.image_license, r.image_artist, r.image_file, %s
                FROM flashcards f
                JOIN flashcard_sets s ON s.id = f.set_id
                JOIN topic_readings r ON r.id = s.reading_id AND r.title = s.title
                JOIN topics t ON t.id = r.topic_id
                WHERE %s AND %s
                ORDER BY hashtextextended(f.id::text, ?) DESC, f.id
                LIMIT ? OFFSET ?
                """.formatted(ReadingRepository.IMAGE_BLOCKED, SHOWN, IN_TOPICS);
        List<FeedCard> cards = new ArrayList<>();
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            var ids = conn.createArrayOf("integer", topicIds.toArray());
            ps.setArray(1, ids);
            ps.setArray(2, ids);
            ps.setArray(3, ids);
            ps.setLong(4, seed);
            ps.setInt(5, limit);
            ps.setInt(6, offset);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    feedCard(rs).ifPresent(cards::add);
                }
            }
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
        return cards;
    }

    // A row as a feed card, or empty if its source or link isn't one the code can vouch for (the
    // same rule ReadingRepository uses before showing a reading).
    private static Optional<FeedCard> feedCard(ResultSet rs) throws SQLException {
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
        return Optional.of(new FeedCard(rs.getLong("id"), rs.getString("front"), rs.getString("back"),
                rs.getInt("topic_id"), rs.getString("topic_name"), source.id(), source.displayName(),
                license.get().label(), license.get().url(), rs.getString("title"), url, ReadingRepository.image(rs)));
    }

    /**
     * The newest sets whose title matches the ILIKE pattern, with their cards and how many people
     * saved any of them, for the admin page.
     */
    public List<AdminSet> adminList(String titlePattern, int limit) {
        String sql = """
                SELECT s.id, s.reading_id, s.title, t.name AS topic, r.source, s.model, s.created_at,
                       (SELECT count(DISTINCT u.user_id) FROM user_flashcards u
                        JOIN flashcards c ON c.id = u.card_id WHERE c.set_id = s.id) AS saved_by,
                       f.id AS card_id, f.front, f.back
                FROM (SELECT * FROM flashcard_sets WHERE title ILIKE ? ORDER BY created_at DESC, id DESC LIMIT ?) s
                JOIN topic_readings r ON r.id = s.reading_id
                JOIN topics t ON t.id = r.topic_id
                JOIN flashcards f ON f.set_id = s.id
                ORDER BY s.created_at DESC, s.id DESC, f.position
                """;
        Map<Long, AdminSet> sets = new LinkedHashMap<>();
        Map<Long, List<SavedCard>> cards = new LinkedHashMap<>();
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, titlePattern);
            ps.setInt(2, limit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long id = rs.getLong("id");
                    if (!sets.containsKey(id)) {
                        String sourceName = Source.fromId(rs.getString("source")).map(Source::displayName)
                                .orElse(rs.getString("source"));
                        sets.put(id, new AdminSet(id, rs.getLong("reading_id"), rs.getString("title"),
                                rs.getString("topic"), sourceName, rs.getString("model"),
                                rs.getObject("created_at", OffsetDateTime.class), rs.getInt("saved_by"), List.of()));
                        cards.put(id, new ArrayList<>());
                    }
                    cards.get(id).add(new SavedCard(rs.getLong("card_id"), rs.getString("front"), rs.getString("back")));
                }
            }
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
        return sets.values().stream()
                .map(set -> new AdminSet(set.id(), set.readingId(), set.title(), set.topic(), set.sourceName(),
                        set.model(), set.createdAt(), set.savedBy(), List.copyOf(cards.get(set.id()))))
                .toList();
    }

    /**
     * An admin's "rewrite": deletes the set, so the background writer makes a new one, and logs it
     * in admin_actions in the same transaction. Users' saved copies of its cards go with it (they
     * were the bad text). Returns false if there was no such set.
     */
    public boolean rewrite(long adminId, String adminIp, long setId, String reason) {
        return Database.inTransaction(dataSource, conn -> {
            String title;
            try (PreparedStatement ps = conn.prepareStatement("DELETE FROM flashcard_sets WHERE id = ? RETURNING title")) {
                ps.setLong(1, setId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        return false;
                    }
                    title = rs.getString(1);
                }
            }
            try (PreparedStatement ps = conn.prepareStatement("""
                    INSERT INTO admin_actions (admin_id, ip, action, target, reason)
                    VALUES (?, CAST(? AS inet), 'rewrite_flashcards', ?, ?)
                    """)) {
                ps.setLong(1, adminId);
                ps.setString(2, ClientIp.normalize(adminIp));
                ps.setString(3, target(setId, title));
                ps.setString(4, reason);
                ps.executeUpdate();
            }
            return true;
        });
    }

    /** "Photosynthesis (#12)", cut so it fits admin_actions.target. */
    static String target(long setId, String title) {
        String suffix = " (#" + setId + ")";
        String name = title.length() + suffix.length() > MAX_TARGET
                ? title.substring(0, MAX_TARGET - suffix.length() - 1).strip() + "…"
                : title;
        return name + suffix;
    }
}
