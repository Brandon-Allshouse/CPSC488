package edu.cpsc488.brainfeed.goal;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

/**
 * Counts a user's learning actions on one UTC day, only from what the server stored when each one
 * happened, never from anything the browser sends:
 * <ul>
 *   <li>right first quiz answers ({@code quiz_attempts}, correct)</li>
 *   <li>right Review retries, which clear a missed question ({@code missed_question_clears})</li>
 *   <li>right first answers to Quick checks ({@code quick_check_answers}, correct; only the first
 *       answer to each question is ever stored)</li>
 *   <li>right checkpoint answers ({@code mastery_checkpoint_questions}, correct)</li>
 *   <li>flashcard reviews of due cards, "Got it" or "Still learning" ({@code flashcard_review_days},
 *       written by DeckRepository.review)</li>
 * </ul>
 * Each of those can only happen once per question or per due card, so sending the same answer
 * twice can't count twice. Wrong answers, wrong retries and watching videos don't count.
 */
public final class LearningActions {

    // A checkpoint lasts at most an hour (mastery_checkpoints_time), so one answered today started
    // no earlier than an hour before midnight. Lets the query use the (user_id, started_at) index.
    private static final String COUNT = """
            SELECT (SELECT count(*) FROM quiz_attempts
                    WHERE user_id = ? AND correct AND answered_at >= ? AND answered_at < ?)
                 + (SELECT count(*) FROM missed_question_clears
                    WHERE user_id = ? AND cleared_at >= ? AND cleared_at < ?)
                 + (SELECT count(*) FROM quick_check_answers
                    WHERE user_id = ? AND correct AND answered_at >= ? AND answered_at < ?)
                 + (SELECT count(*) FROM mastery_checkpoint_questions q
                    JOIN mastery_checkpoints c ON c.id = q.checkpoint_id
                    WHERE c.user_id = ? AND c.started_at >= ?
                      AND q.correct AND q.answered_at >= ? AND q.answered_at < ?)
                 + COALESCE((SELECT reviews FROM flashcard_review_days WHERE user_id = ? AND day = ?), 0)
            """;

    /** Static helpers only. */
    private LearningActions() {
    }

    /** The user's learning actions from 00:00 UTC on {@code day} up to the next midnight. */
    public static int count(Connection conn, long userId, LocalDate day) throws SQLException {
        OffsetDateTime start = day.atStartOfDay().atOffset(ZoneOffset.UTC);
        OffsetDateTime end = start.plusDays(1);
        try (PreparedStatement ps = conn.prepareStatement(COUNT)) {
            int i = 1;
            for (int table = 0; table < 3; table++) {
                ps.setLong(i++, userId);
                ps.setObject(i++, start);
                ps.setObject(i++, end);
            }
            ps.setLong(i++, userId);
            ps.setObject(i++, start.minusHours(1));
            ps.setObject(i++, start);
            ps.setObject(i++, end);
            ps.setLong(i++, userId);
            ps.setObject(i, day);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getInt(1);
            }
        }
    }
}
