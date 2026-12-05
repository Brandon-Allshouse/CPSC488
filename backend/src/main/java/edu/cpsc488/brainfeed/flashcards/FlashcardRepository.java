package edu.cpsc488.brainfeed.flashcards;

import edu.cpsc488.brainfeed.ClientIp;
import edu.cpsc488.brainfeed.db.Database;
import edu.cpsc488.brainfeed.reading.ReadingRepository;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Reads and writes the shared flashcard sets ({@code flashcard_sets} and {@code flashcards} in
 * R__schema.sql): one set per video or Quick read, written once by the LLM and read by everyone.
 * Also finds the text a set is written from. Users' own decks are in {@link DeckRepository}.
 */
public class FlashcardRepository {

    // How a set's source is stored in flashcard_sets.source.
    static final String TRANSCRIPT = "transcript";
    static final String DESCRIPTION = "description";
    static final String READING = "reading";
    // admin_actions.target is at most 100 characters
    static final int MAX_TARGET = 100;

    /** One saved card. id is what users add to their deck. */
    public record SavedCard(long id, String front, String back) {
    }

    /** A saved set. source is transcript, description or reading; title is the video's or the reading's. */
    public record SavedSet(long id, String source, String title, List<SavedCard> cards) {
    }

    /**
     * What the prompt needs about a video. studySource is what its summary was written from
     * (video_study.source), or null without one: a video whose summary came from the description
     * has no usable captions, so the generator doesn't ask YouTube for them again.
     */
    record VideoInfo(String title, String channel, String topic, String studySource) {
    }

    /** A Quick read people can see: its title, topic name, text and where it's from ("Wikibooks"). */
    record ReadingInfo(String title, String topic, String text, String sourceName) {
    }

    /** A set as admins see it, cards included, so they can judge it before rewriting it. */
    public record AdminSet(long id, String youtubeId, Long readingId, String title, String source, String model,
                           OffsetDateTime createdAt, int savedBy, List<SavedCard> cards) {
    }

    private final DataSource dataSource;

    /** Wired up in App. */
    public FlashcardRepository(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    /** The saved set for a source, cards in order. Empty if none has been written yet. */
    Optional<SavedSet> find(FlashcardSource source) {
        String sql = """
                SELECT s.id, s.source, s.title, f.id AS card_id, f.front, f.back
                FROM flashcard_sets s JOIN flashcards f ON f.set_id = s.id
                WHERE %s = ?
                ORDER BY f.position
                """.formatted(source.isVideo() ? "s.youtube_id" : "s.reading_id");
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            bindSource(ps, 1, source);
            try (ResultSet rs = ps.executeQuery()) {
                SavedSet set = null;
                List<SavedCard> cards = new ArrayList<>();
                while (rs.next()) {
                    if (set == null) {
                        set = new SavedSet(rs.getLong("id"), rs.getString("source"), rs.getString("title"), cards);
                    }
                    cards.add(new SavedCard(rs.getLong("card_id"), rs.getString("front"), rs.getString("back")));
                }
                return set == null ? Optional.empty()
                        : Optional.of(new SavedSet(set.id(), set.source(), set.title(), List.copyOf(cards)));
            }
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    /** The video's details, or empty if it isn't in our database (or was banned). */
    Optional<VideoInfo> videoInfo(String youtubeId) {
        String sql = """
                SELECT v.title, v.channel_title, t.name, s.source FROM videos v
                JOIN topics t ON t.id = v.topic_id
                LEFT JOIN video_study s ON s.youtube_id = v.youtube_id
                WHERE v.youtube_id = ?
                """;
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, youtubeId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next()
                        ? Optional.of(new VideoInfo(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4)))
                        : Optional.empty();
            }
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * A Quick read by its id, only if the feed would show it (ReadingRepository.byId: something was
     * found, neither the reading nor its topic is hidden, and the topic is listed). Empty otherwise,
     * so cards are never written from, or shown for, a reading nobody can see.
     */
    Optional<ReadingInfo> reading(long readingId) {
        return new ReadingRepository(dataSource).byId(readingId)
                .map(r -> new ReadingInfo(r.title(), r.topicName(), r.extract(), r.sourceName()));
    }

    /**
     * Deletes one set (its cards and everyone's saved copies go with it). Used when a reading's
     * row now holds a different item than the set was written from. Returns whether it was there.
     */
    boolean delete(long setId) {
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement("DELETE FROM flashcard_sets WHERE id = ?")) {
            ps.setLong(1, setId);
            return ps.executeUpdate() > 0;
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * Saves a set and its cards in one transaction. Does nothing if the source already has one, or
     * if its video or topic was deleted while the model was writing. Returns whether it saved.
     */
    boolean save(FlashcardSource source, String sourceKind, String title, List<FlashcardParser.Card> cards, String model) {
        String insertSet = source.isVideo()
                ? """
                  INSERT INTO flashcard_sets (youtube_id, source, title, model)
                  SELECT youtube_id, ?, ?, ? FROM videos WHERE youtube_id = ?
                  ON CONFLICT DO NOTHING RETURNING id
                  """
                : """
                  INSERT INTO flashcard_sets (reading_id, source, title, model)
                  SELECT id, ?, ?, ? FROM topic_readings WHERE id = ?
                  ON CONFLICT DO NOTHING RETURNING id
                  """;
        return Database.inTransaction(dataSource, conn -> {
            long setId;
            try (PreparedStatement ps = conn.prepareStatement(insertSet)) {
                ps.setString(1, sourceKind);
                ps.setString(2, title);
                ps.setString(3, model);
                bindSource(ps, 4, source);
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
     * The newest sets whose title matches the ILIKE pattern, with their cards and how many people
     * saved any of them, for the admin page.
     */
    public List<AdminSet> adminList(String titlePattern, int limit) {
        String sql = """
                SELECT s.id, s.youtube_id, s.reading_id, s.title, s.source, s.model, s.created_at,
                       (SELECT count(DISTINCT u.user_id) FROM user_flashcards u
                        JOIN flashcards c ON c.id = u.card_id WHERE c.set_id = s.id) AS saved_by,
                       f.id AS card_id, f.front, f.back
                FROM (SELECT * FROM flashcard_sets WHERE title ILIKE ? ORDER BY created_at DESC, id DESC LIMIT ?) s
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
                        long readingId = rs.getLong("reading_id");
                        Long topic = rs.wasNull() ? null : readingId;
                        sets.put(id, new AdminSet(id, rs.getString("youtube_id"), topic,
                                rs.getString("title"), rs.getString("source"), rs.getString("model"),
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
                .map(set -> new AdminSet(set.id(), set.youtubeId(), set.readingId(), set.title(), set.source(),
                        set.model(), set.createdAt(), set.savedBy(), List.copyOf(cards.get(set.id()))))
                .toList();
    }

    /**
     * An admin's "rewrite": deletes the set, so the next person who opens its video or reading gets
     * a new one, and logs it in admin_actions in the same transaction. Users' saved copies of its
     * cards go with it (they were the bad text). Returns false if there was no such set.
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

    /** Binds the source's key (video id or topic id) at the given position. */
    private static void bindSource(PreparedStatement ps, int index, FlashcardSource source) throws SQLException {
        if (source.isVideo()) {
            ps.setString(index, source.youtubeId());
        } else {
            ps.setObject(index, source.readingId(), Types.BIGINT);
        }
    }
}
