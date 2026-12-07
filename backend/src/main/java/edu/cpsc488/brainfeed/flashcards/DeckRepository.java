package edu.cpsc488.brainfeed.flashcards;

import edu.cpsc488.brainfeed.db.Database;
import edu.cpsc488.brainfeed.reading.Source;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Each user's "My flashcards" deck ({@code user_flashcards} in R__schema.sql): which shared cards
 * they added, and where each one is in the Leitner boxes. Every query is scoped to the user id
 * from the session, so nobody can read or change someone else's deck. Deleting the account, or the
 * card's set, deletes the rows (ON DELETE CASCADE).
 */
public class DeckRepository {

    // Plenty for a semester of study, and keeps one deck (and the list response) small. Checked
    // under a lock on the user row, so parallel adds can't go past it.
    public static final int MAX_CARDS = 500;

    /**
     * One card in a deck, with the Quick read it was written from (its title when the set was
     * written, its topic and source) so the page can say where it came from.
     */
    public record DeckCard(long id, String front, String back, int box, Instant dueAt, Instant addedAt,
                           String title, String topicName, String source, String sourceName, long readingId) {
    }

    /** What adding cards did: how many were new, and how many the deck holds now. */
    public record Added(int added, int total) {
    }

    /** What a review did. NOT_DUE leaves the card as it was. */
    public enum ReviewStatus { REVIEWED, NOT_DUE }

    /** The card's box and next due time after a review (unchanged for NOT_DUE). */
    public record Reviewed(ReviewStatus status, int box, Instant dueAt) {
    }

    /** Thrown inside the add transaction when the deck would go past MAX_CARDS; nothing is added. */
    public static final class DeckFullException extends RuntimeException {
        public DeckFullException() {
            super("deck full");
        }
    }

    private final DataSource dataSource;

    /** Wired up in App. */
    public DeckRepository(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    /** The user's whole deck, due first (soonest due at the top), then oldest added. */
    public List<DeckCard> list(long userId) {
        String sql = """
                SELECT f.id, f.front, f.back, u.box, u.due_at, u.added_at,
                       s.title, s.reading_id, r.source, t.name AS topic_name
                FROM user_flashcards u
                JOIN flashcards f ON f.id = u.card_id
                JOIN flashcard_sets s ON s.id = f.set_id
                JOIN topic_readings r ON r.id = s.reading_id
                JOIN topics t ON t.id = r.topic_id
                WHERE u.user_id = ?
                ORDER BY u.due_at, u.added_at, f.id
                LIMIT ?
                """;
        List<DeckCard> cards = new ArrayList<>();
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            ps.setInt(2, MAX_CARDS);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String source = rs.getString("source");
                    String sourceName = Source.fromId(source).map(Source::displayName).orElse(source);
                    cards.add(new DeckCard(rs.getLong("id"), rs.getString("front"), rs.getString("back"),
                            rs.getInt("box"), instant(rs, "due_at"), instant(rs, "added_at"),
                            rs.getString("title"), rs.getString("topic_name"), source, sourceName,
                            rs.getLong("reading_id")));
                }
            }
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
        return cards;
    }

    /**
     * Adds these shared cards to the user's deck in box 1, due at {@code now}. Cards already in the
     * deck are left as they are; ids that aren't cards are skipped. Throws
     * {@link DeckFullException} (adding nothing) if the new ones would take the deck past
     * {@link #MAX_CARDS}.
     */
    public Added add(long userId, Collection<Long> cardIds, Instant now) {
        return Database.inTransaction(dataSource, conn -> {
            // Locks the user's row, so two adds at once take turns at the count below.
            try (PreparedStatement ps = conn.prepareStatement("SELECT 1 FROM users WHERE id = ? FOR NO KEY UPDATE")) {
                ps.setLong(1, userId);
                ps.executeQuery().close();
            }
            int total = count(conn, userId);
            int fresh;
            try (PreparedStatement ps = conn.prepareStatement("""
                    SELECT count(*) FROM flashcards f WHERE f.id = ANY (?)
                      AND NOT EXISTS (SELECT 1 FROM user_flashcards u WHERE u.user_id = ? AND u.card_id = f.id)
                    """)) {
                ps.setArray(1, conn.createArrayOf("bigint", cardIds.toArray()));
                ps.setLong(2, userId);
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    fresh = rs.getInt(1);
                }
            }
            if (total + fresh > MAX_CARDS) {
                throw new DeckFullException();
            }
            int added;
            try (PreparedStatement ps = conn.prepareStatement("""
                    INSERT INTO user_flashcards (user_id, card_id, box, due_at)
                    SELECT ?, f.id, 1, ? FROM flashcards f WHERE f.id = ANY (?)
                    ON CONFLICT (user_id, card_id) DO NOTHING
                    """)) {
                ps.setLong(1, userId);
                ps.setObject(2, OffsetDateTime.ofInstant(now, ZoneOffset.UTC));
                ps.setArray(3, conn.createArrayOf("bigint", cardIds.toArray()));
                added = ps.executeUpdate();
            }
            return new Added(added, total + added);
        });
    }

    /**
     * Records "Got it" or "Still learning" for one of the user's cards at {@code now}. Empty if
     * the card isn't in their deck. A card that isn't due yet is left alone (NOT_DUE), so
     * reviewing early, or the same answer sent twice, can't push it up the boxes. A review that
     * goes through also counts toward the daily goal, in the same transaction.
     */
    public Optional<Reviewed> review(long userId, long cardId, boolean gotIt, Instant now) {
        return Database.inTransaction(dataSource, conn -> {
            int box;
            Instant dueAt;
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT box, due_at FROM user_flashcards WHERE user_id = ? AND card_id = ? FOR UPDATE")) {
                ps.setLong(1, userId);
                ps.setLong(2, cardId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        return Optional.empty();
                    }
                    box = rs.getInt("box");
                    dueAt = instant(rs, "due_at");
                }
            }
            if (!Leitner.isDue(dueAt, now)) {
                return Optional.of(new Reviewed(ReviewStatus.NOT_DUE, box, dueAt));
            }
            Leitner.Next next = Leitner.review(box, gotIt, now);
            try (PreparedStatement ps = conn.prepareStatement("""
                    UPDATE user_flashcards SET box = ?, due_at = ?, reviewed_at = ?
                    WHERE user_id = ? AND card_id = ?
                    """)) {
                ps.setInt(1, next.box());
                ps.setObject(2, OffsetDateTime.ofInstant(next.dueAt(), ZoneOffset.UTC));
                ps.setObject(3, OffsetDateTime.ofInstant(now, ZoneOffset.UTC));
                ps.setLong(4, userId);
                ps.setLong(5, cardId);
                ps.executeUpdate();
            }
            countReview(conn, userId, LocalDate.ofInstant(now, ZoneOffset.UTC));
            return Optional.of(new Reviewed(ReviewStatus.REVIEWED, next.box(), next.dueAt()));
        });
    }

    /**
     * Adds one to the user's flashcard reviews for this UTC day ({@code flashcard_review_days}),
     * which the daily goal counts (goal/LearningActions). The upsert is atomic, so reviews of two
     * cards at once both count. Only today's row is ever read, so older ones are deleted here.
     */
    private static void countReview(Connection conn, long userId, LocalDate day) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("""
                INSERT INTO flashcard_review_days (user_id, day, reviews) VALUES (?, ?, 1)
                ON CONFLICT (user_id, day) DO UPDATE SET reviews = flashcard_review_days.reviews + 1
                """)) {
            ps.setLong(1, userId);
            ps.setObject(2, day);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = conn.prepareStatement(
                "DELETE FROM flashcard_review_days WHERE user_id = ? AND day < ?")) {
            ps.setLong(1, userId);
            ps.setObject(2, day);
            ps.executeUpdate();
        }
    }

    /** Takes a card out of the user's deck. False if it wasn't there. */
    public boolean remove(long userId, long cardId) {
        String sql = "DELETE FROM user_flashcards WHERE user_id = ? AND card_id = ?";
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            ps.setLong(2, cardId);
            return ps.executeUpdate() > 0;
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    /** Which of these cards are already in the user's deck, so the set view can mark them. */
    public Set<Long> savedAmong(long userId, Collection<Long> cardIds) {
        if (cardIds.isEmpty()) {
            return Set.of();
        }
        String sql = "SELECT card_id FROM user_flashcards WHERE user_id = ? AND card_id = ANY (?)";
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            ps.setArray(2, conn.createArrayOf("bigint", cardIds.toArray()));
            Set<Long> saved = new HashSet<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    saved.add(rs.getLong(1));
                }
            }
            return saved;
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    private static int count(Connection conn, long userId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("SELECT count(*) FROM user_flashcards WHERE user_id = ?")) {
            ps.setLong(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getInt(1);
            }
        }
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        return rs.getObject(column, OffsetDateTime.class).toInstant();
    }
}
