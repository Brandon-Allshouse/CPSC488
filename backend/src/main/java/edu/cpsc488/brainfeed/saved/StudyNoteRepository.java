package edu.cpsc488.brainfeed.saved;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** Reads and writes the {@code study_notes} table. Every query is limited to one user's rows. */
public class StudyNoteRepository {
    private final DataSource dataSource;

    /** Wired up in App. */
    public StudyNoteRepository(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    /** All the user's notes, newest edit first. */
    public List<StudyNote> list(long userId) {
        String sql = """
                SELECT youtube_id, note, updated_at
                FROM study_notes
                WHERE user_id = ?
                ORDER BY updated_at DESC, youtube_id
                """;
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setLong(1, userId);
            List<StudyNote> notes = new ArrayList<>();
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) notes.add(read(result));
            }
            return notes;
        } catch (SQLException exception) {
            throw new RuntimeException(exception);
        }
    }

    /**
     * Saves the note (an empty one clears it). Only works for a video in this user's notebook,
     * so the result is empty for any other id, including one another user saved.
     *
     * <p>FOR KEY SHARE waits for a removal of the same entry that's under way, and then finds
     * nothing, so a note saved while its video is being removed is a "not found" instead of a
     * foreign key error.
     */
    public Optional<StudyNote> save(long userId, String youtubeId, String note) {
        String sql = """
                INSERT INTO study_notes (user_id, youtube_id, note)
                SELECT user_id, youtube_id, ? FROM saved_videos
                WHERE user_id = ? AND youtube_id = ?
                FOR KEY SHARE
                ON CONFLICT (user_id, youtube_id)
                DO UPDATE SET note = EXCLUDED.note, updated_at = now()
                RETURNING youtube_id, note, updated_at
                """;
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, note);
            statement.setLong(2, userId);
            statement.setString(3, youtubeId);
            try (ResultSet result = statement.executeQuery()) {
                return result.next() ? Optional.of(read(result)) : Optional.empty();
            }
        } catch (SQLException exception) {
            throw new RuntimeException(exception);
        }
    }

    /** One study_notes row. */
    private static StudyNote read(ResultSet result) throws SQLException {
        return new StudyNote(result.getString("youtube_id"), result.getString("note"),
                result.getObject("updated_at", OffsetDateTime.class));
    }
}
