package edu.cpsc488.brainfeed.study;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import edu.cpsc488.brainfeed.db.Database;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

/** Reads and writes the {@code video_study} table (R__schema.sql). */
public class StudyRepository {

    /** What the prompt needs to know about a video. All of it came from YouTube, so it's untrusted. */
    public record VideoInfo(String title, String channel, String topic) {
    }

    private static final Logger log = LoggerFactory.getLogger(StudyRepository.class);
    // Rows read per round trip when checking every saved quiz (see findSaved).
    static final int FETCH_SIZE = 200;
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final TypeReference<List<StudyMaterial.Question>> QUESTIONS = new TypeReference<>() {
    };

    // A quiz from before the 5-question prompt (quiz_version NULL) that has fewer questions than
    // that. The ? is StudyMaterial.MAX_QUESTIONS.
    private static final String OUTDATED = "(quiz_version IS NULL AND jsonb_array_length(questions) < ?)";

    private final DataSource dataSource;

    /** Wired up in App. */
    public StudyRepository(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    /** The saved summary and quiz, answers included. Empty if none has been written yet. */
    Optional<StudyMaterial> find(String youtubeId) {
        String sql = "SELECT summary, questions, source FROM video_study WHERE youtube_id = ?";
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, youtubeId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                List<StudyMaterial.Question> questions = MAPPER.readValue(rs.getString("questions"), QUESTIONS);
                return Optional.of(new StudyMaterial(rs.getString("summary"), questions,
                        StudyMaterial.Source.fromDatabase(rs.getString("source"))));
            }
        } catch (SQLException | JsonProcessingException e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * The saved quiz if it's an older, shorter one waiting to be topped up to
     * {@link StudyMaterial#MAX_QUESTIONS} questions (see {@link StudyParser#toppedUp}), else empty.
     * A quiz written by the current prompt is never topped up, even with fewer questions: asking
     * the same prompt again would mostly bring back the facts it already has.
     */
    Optional<StudyMaterial> findOutdated(String youtubeId) {
        String sql = "SELECT summary, questions, source FROM video_study WHERE youtube_id = ? AND " + OUTDATED;
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, youtubeId);
            ps.setInt(2, StudyMaterial.MAX_QUESTIONS);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                List<StudyMaterial.Question> questions = MAPPER.readValue(rs.getString("questions"), QUESTIONS);
                return Optional.of(new StudyMaterial(rs.getString("summary"), questions,
                        StudyMaterial.Source.fromDatabase(rs.getString("source"))));
            }
        } catch (SQLException | JsonProcessingException e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * Which of these videos already have study material that doesn't need topping up. One query
     * for a whole feed page, so lining up summaries ahead of time doesn't slow the feed down.
     */
    Set<String> withMaterial(Collection<String> youtubeIds) {
        if (youtubeIds.isEmpty()) {
            return Set.of();
        }
        String sql = "SELECT youtube_id FROM video_study WHERE youtube_id = ANY(?) AND NOT " + OUTDATED;
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setArray(1, conn.createArrayOf("text", youtubeIds.toArray()));
            ps.setInt(2, StudyMaterial.MAX_QUESTIONS);
            Set<String> found = new HashSet<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    found.add(rs.getString(1));
                }
            }
            return found;
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    /** A saved row as it was when read: deleting by both keeps a newer rewrite from being deleted. */
    record Saved(String youtubeId, OffsetDateTime createdAt) {
    }

    /**
     * Every saved summary and quiz that {@code bad} is true for. Read through a cursor {@link #FETCH_SIZE} rows
     * at a time (Postgres only does that inside a transaction), so a big table isn't loaded all at once.
     * A row that can't be read (a question missing its options, say) is logged and skipped, so one
     * odd row doesn't stop every other row from being checked, at every startup.
     */
    List<Saved> findSaved(Predicate<StudyMaterial> bad) {
        String sql = "SELECT youtube_id, summary, questions, source, created_at FROM video_study";
        return Database.inTransaction(dataSource, conn -> {
            List<Saved> found = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setFetchSize(FETCH_SIZE);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        String youtubeId = rs.getString("youtube_id");
                        try {
                            StudyMaterial material = new StudyMaterial(rs.getString("summary"),
                                    MAPPER.readValue(rs.getString("questions"), QUESTIONS),
                                    StudyMaterial.Source.fromDatabase(rs.getString("source")));
                            if (bad.test(material)) {
                                found.add(new Saved(youtubeId, rs.getObject("created_at", OffsetDateTime.class)));
                            }
                        } catch (JsonProcessingException | RuntimeException e) {
                            log.warn("Skipped the saved quiz for video {}: it can't be read ({})", youtubeId, e.toString());
                        }
                    }
                }
            }
            return found;
        });
    }

    /**
     * Deletes these saved rows so the next person who opens each video gets a new one, the same
     * way an admin's "rewrite quiz" does (AdminRepository.rewriteQuiz): points already earned stay.
     * A row rewritten since it was read has a new created_at and is left alone. Returns how many
     * were deleted.
     */
    int deleteSaved(List<Saved> rows) {
        if (rows.isEmpty()) {
            return 0;
        }
        return Database.inTransaction(dataSource, conn -> {
            int deleted = 0;
            try (PreparedStatement ps = conn.prepareStatement(
                    "DELETE FROM video_study WHERE youtube_id = ? AND created_at = ?")) {
                for (Saved row : rows) {
                    ps.setString(1, row.youtubeId());
                    ps.setObject(2, row.createdAt());
                    deleted += ps.executeUpdate();
                }
            }
            return deleted;
        });
    }

    /** The video's title, channel and topic name, or empty if it isn't in our database (or was banned). */
    Optional<VideoInfo> videoInfo(String youtubeId) {
        String sql = """
                SELECT v.title, v.channel_title, t.name FROM videos v
                JOIN topics t ON t.id = v.topic_id
                WHERE v.youtube_id = ?
                """;
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, youtubeId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next()
                        ? Optional.of(new VideoInfo(rs.getString(1), rs.getString(2), rs.getString(3)))
                        : Optional.empty();
            }
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * Saves the material. Does nothing if the video already has some, or if it was banned (and so
     * deleted) while the model was writing.
     */
    void save(String youtubeId, StudyMaterial material, String model) {
        String sql = """
                INSERT INTO video_study (youtube_id, summary, questions, model, source, quiz_version)
                SELECT youtube_id, ?, CAST(? AS jsonb), ?, ?, ? FROM videos WHERE youtube_id = ?
                ON CONFLICT (youtube_id) DO NOTHING
                """;
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, material.summary());
            ps.setString(2, MAPPER.writeValueAsString(material.questions()));
            ps.setString(3, model);
            ps.setString(4, material.source().value());
            ps.setInt(5, StudyPrompt.QUIZ_VERSION);
            ps.setString(6, youtubeId);
            ps.executeUpdate();
        } catch (SQLException | JsonProcessingException e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * Replaces an older quiz's questions with the topped-up list ({@link StudyParser#toppedUp}) and
     * marks it current, so it isn't topped up again. Only if the saved questions are still exactly
     * {@code old}'s: a quiz rewritten, banned or topped up meanwhile is left alone. The summary,
     * source, model and created_at stay, and topped_up_at counts it toward the daily limit.
     * Returns whether it was saved.
     *
     * <p>The comparison leaves out each question's "type": older quizzes were saved without one,
     * but {@code old} is written back with "multiple_choice" filled in.
     */
    boolean topUp(String youtubeId, StudyMaterial old, StudyMaterial toppedUp) {
        String sql = """
                UPDATE video_study SET questions = CAST(? AS jsonb), quiz_version = ?, topped_up_at = now()
                WHERE youtube_id = ? AND quiz_version IS NULL
                  AND %1$s = %2$s
                """.formatted(untyped("questions"), untyped("CAST(? AS jsonb)"));
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, MAPPER.writeValueAsString(toppedUp.questions()));
            ps.setInt(2, StudyPrompt.QUIZ_VERSION);
            ps.setString(3, youtubeId);
            ps.setString(4, MAPPER.writeValueAsString(old.questions()));
            return ps.executeUpdate() == 1;
        } catch (SQLException | JsonProcessingException e) {
            throw new RuntimeException(e);
        }
    }

    /** SQL for a questions array with "type" taken out of every question, in the same order. */
    private static String untyped(String questions) {
        return "(SELECT coalesce(jsonb_agg(q - 'type' ORDER BY n), '[]'::jsonb) FROM jsonb_array_elements("
                + questions + ") WITH ORDINALITY AS e(q, n))";
    }

    /**
     * How many videos got study material in the last 24 hours, for the daily limit. A top-up costs
     * as much model time as a new quiz, so one in the last 24 hours counts too.
     */
    int writtenInLastDay() {
        String sql = """
                SELECT (SELECT count(*) FROM video_study WHERE created_at > now() - interval '1 day')
                     + (SELECT count(*) FROM video_study WHERE topped_up_at > now() - interval '1 day')
                """;
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            rs.next();
            return rs.getInt(1);
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }
}
