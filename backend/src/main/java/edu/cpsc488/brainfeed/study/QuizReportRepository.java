package edu.cpsc488.brainfeed.study;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;

/** Writes the {@code quiz_reports} table (R__schema.sql). Admins read it through AdminRepository. */
public class QuizReportRepository {

    private final DataSource dataSource;

    /** Wired up in App. */
    public QuizReportRepository(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    /**
     * Saves the user's report on a video's summary and quiz, replacing their earlier one. Returns
     * whether an earlier report was replaced, or empty if the video has no quiz (never written, or
     * deleted by a rewrite or a ban).
     *
     * @param details already cleaned (QuizReportController.cleanDetails), or null
     */
    public Optional<Boolean> report(long userId, String youtubeId, String reason, String details) {
        // xmax is 0 on a freshly inserted row and set on one the ON CONFLICT branch updated, which
        // is how Postgres tells the two apart in a single statement.
        String sql = """
                INSERT INTO quiz_reports (user_id, youtube_id, reason, details)
                SELECT ?, youtube_id, ?, ? FROM video_study WHERE youtube_id = ?
                ON CONFLICT (user_id, youtube_id) DO UPDATE
                SET reason = EXCLUDED.reason, details = EXCLUDED.details, reported_at = now()
                RETURNING xmax <> 0 AS updated
                """;
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            ps.setString(2, reason);
            ps.setString(3, details);
            ps.setString(4, youtubeId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(rs.getBoolean("updated")) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }
}
