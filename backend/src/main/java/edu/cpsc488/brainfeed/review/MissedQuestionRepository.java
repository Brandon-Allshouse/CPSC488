package edu.cpsc488.brainfeed.review;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import edu.cpsc488.brainfeed.db.Database;
import edu.cpsc488.brainfeed.study.StudyMaterial;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * "Review what you missed": the quiz questions a user got wrong on their first answer, and
 * retrying them. The misses come from {@code quiz_attempts}; a correct retry only adds a row to
 * {@code missed_question_clears} (R__schema.sql), so retries never earn points or
 * change the leaderboard.
 */
public class MissedQuestionRepository {

    // A cap so one request can't build a huge list. 200 is weeks of quizzes for anyone; past that
    // only the newest show, and the older ones come back into view as the user clears these.
    static final int LIMIT = 200;
    // Every saved question has exactly this many options (StudyParser makes sure).
    private static final int OPTIONS = StudyMaterial.OPTIONS;

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** The whole list: {@code total} is how many questions are in {@code topics}. */
    public record MissedQuestions(int total, List<Topic> topics) {
    }

    /** {@code subject} is the parent topic's name, or null when the topic is itself a subject. */
    public record Topic(int topicId, String topic, String subject, List<Question> questions) {
    }

    /** One missed question. Never has the answer or explanation: those only come back from a retry. */
    public record Question(String youtubeId, String videoTitle, String creator, int questionIndex, String question,
                           List<String> options, int yourChoice, Instant missedAt) {
    }

    /** One row of the list query, before it's grouped by topic. */
    record Row(int topicId, String topic, String subject, Question question) {
    }

    /** A question as stored in video_study, with its answer. */
    record StoredQuestion(String question, List<String> options, int answerIndex, String explanation) {
    }

    /** What a retry found. {@code cleared} is true when this retry took the question off the list. */
    public record Retry(boolean correct, int answerIndex, String explanation, boolean cleared) {
    }

    private final DataSource dataSource;

    /** Wired up in App. */
    public MissedQuestionRepository(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    /**
     * The user's wrong first answers that aren't cleared yet, newest first, grouped by topic. Joining
     * video_study leaves out answers whose quiz was deleted (their youtube_id is NULL by then).
     */
    public MissedQuestions list(long userId) {
        String sql = """
                SELECT a.youtube_id, a.question_index, a.choice, a.answered_at,
                       v.title, v.channel_title, t.id AS topic_id, t.name AS topic, p.name AS subject,
                       s.questions -> a.question_index::int AS stored
                FROM quiz_attempts a
                JOIN video_study s ON s.youtube_id = a.youtube_id
                JOIN videos v ON v.youtube_id = a.youtube_id
                JOIN topics t ON t.id = v.topic_id
                LEFT JOIN topics p ON p.id = t.parent_id
                WHERE a.user_id = ? AND NOT a.correct
                  AND a.question_index < jsonb_array_length(s.questions)
                  AND NOT EXISTS (SELECT 1 FROM missed_question_clears c
                                  WHERE c.user_id = a.user_id AND c.youtube_id = a.youtube_id
                                    AND c.question_index = a.question_index)
                ORDER BY a.answered_at DESC, a.id DESC
                LIMIT ?
                """;
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            ps.setInt(2, LIMIT);
            List<Row> rows = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Optional<StoredQuestion> stored = parse(rs.getString("stored"));
                    if (stored.isEmpty()) {
                        continue;
                    }
                    Question question = new Question(rs.getString("youtube_id"), rs.getString("title"), rs.getString("channel_title"),
                            rs.getInt("question_index"), stored.get().question(), stored.get().options(),
                            rs.getInt("choice"), rs.getObject("answered_at", OffsetDateTime.class).toInstant());
                    rows.add(new Row(rs.getInt("topic_id"), rs.getString("topic"), rs.getString("subject"), question));
                }
            }
            return group(rows);
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * Checks a retry against the saved quiz. Empty when the question isn't on the user's list right
     * now (never answered, answered right, already cleared, or the quiz is gone), so the caller can
     * give one 404 for all of them.
     *
     * <p>A correct retry inserts the clear with ON CONFLICT DO NOTHING. When several arrive at once,
     * the primary key lets exactly one insert; the others find nothing inserted and get empty too,
     * the same as if they'd come a moment later.
     */
    public Optional<Retry> retry(long userId, String youtubeId, int questionIndex, int choice) {
        return Database.inTransaction(dataSource, conn -> {
            Optional<StoredQuestion> stored = missedQuestion(conn, userId, youtubeId, questionIndex);
            if (stored.isEmpty()) {
                return Optional.empty();
            }
            StoredQuestion question = stored.get();
            boolean correct = choice == question.answerIndex();
            if (correct && !insertClear(conn, userId, youtubeId, questionIndex)) {
                return Optional.empty();
            }
            return Optional.of(new Retry(correct, question.answerIndex(), question.explanation(), correct));
        });
    }

    /** The stored question if the user missed it and hasn't cleared it yet, otherwise empty. */
    private static Optional<StoredQuestion> missedQuestion(Connection conn, long userId, String youtubeId,
                                                           int questionIndex) throws SQLException {
        String sql = """
                SELECT s.questions -> a.question_index::int
                FROM quiz_attempts a
                JOIN video_study s ON s.youtube_id = a.youtube_id
                WHERE a.user_id = ? AND a.youtube_id = ? AND a.question_index = ? AND NOT a.correct
                  AND NOT EXISTS (SELECT 1 FROM missed_question_clears c
                                  WHERE c.user_id = a.user_id AND c.youtube_id = a.youtube_id
                                    AND c.question_index = a.question_index)
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            ps.setString(2, youtubeId);
            ps.setInt(3, questionIndex);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? parse(rs.getString(1)) : Optional.empty();
            }
        }
    }

    // INSERT ... SELECT from video_study, so a quiz deleted mid-retry inserts nothing instead of
    // failing on the foreign key.
    private static boolean insertClear(Connection conn, long userId, String youtubeId, int questionIndex)
            throws SQLException {
        String sql = """
                INSERT INTO missed_question_clears (user_id, youtube_id, question_index)
                SELECT ?, youtube_id, ? FROM video_study WHERE youtube_id = ?
                ON CONFLICT DO NOTHING
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            ps.setInt(2, questionIndex);
            ps.setString(3, youtubeId);
            return ps.executeUpdate() == 1;
        }
    }

    /**
     * Reads one stored question. StudyParser checked it before it was saved, but it's still LLM
     * output, so anything unexpected (missing, wrong types, not 4 options) is empty and that row is
     * skipped rather than turning into a 500.
     */
    static Optional<StoredQuestion> parse(String json) {
        if (json == null) {
            return Optional.empty();
        }
        JsonNode node;
        try {
            node = MAPPER.readTree(json);
        } catch (JsonProcessingException e) {
            return Optional.empty();
        }
        if (node == null || !node.isObject()) {
            return Optional.empty();
        }
        JsonNode question = node.get("question");
        JsonNode options = node.get("options");
        JsonNode answer = node.get("answerIndex");
        JsonNode explanation = node.get("explanation");
        if (question == null || !question.isTextual()
                || options == null || !options.isArray() || options.size() != OPTIONS
                || answer == null || !answer.isIntegralNumber() || !answer.canConvertToInt()
                || answer.intValue() < 0 || answer.intValue() >= OPTIONS
                || explanation == null || !explanation.isTextual()) {
            return Optional.empty();
        }
        List<String> texts = new ArrayList<>();
        for (JsonNode option : options) {
            if (!option.isTextual()) {
                return Optional.empty();
            }
            texts.add(option.textValue());
        }
        return Optional.of(new StoredQuestion(question.textValue(), List.copyOf(texts), answer.intValue(),
                explanation.textValue()));
    }

    /**
     * Groups rows (already newest first) by topic. A topic's place is where its newest miss is, and
     * its questions keep the newest-first order.
     */
    static MissedQuestions group(List<Row> rows) {
        Map<Integer, Topic> topics = new LinkedHashMap<>();
        for (Row row : rows) {
            topics.computeIfAbsent(row.topicId(),
                    id -> new Topic(id, row.topic(), row.subject(), new ArrayList<>()))
                    .questions().add(row.question());
        }
        List<Topic> grouped = topics.values().stream()
                .map(t -> new Topic(t.topicId(), t.topic(), t.subject(), List.copyOf(t.questions())))
                .toList();
        return new MissedQuestions(rows.size(), grouped);
    }
}
