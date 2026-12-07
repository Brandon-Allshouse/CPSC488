package edu.cpsc488.brainfeed.review;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import edu.cpsc488.brainfeed.ApiException;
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
 * retrying them, both on the Review tab and in the feed's Review cards. The misses come from
 * {@code quiz_attempts}; a correct retry only adds a row to {@code missed_question_clears} and a
 * wrong one only moves {@code missed_question_schedule} (R__schema.sql, timing in
 * {@link ReviewSchedule}), so retries never earn points or change the leaderboard.
 */
public class MissedQuestionRepository {

    // A cap so one request can't build a huge list. 200 is weeks of quizzes for anyone; past that
    // only the newest show, and the older ones come back into view as the user clears these.
    static final int LIMIT = 200;
    /** The most due questions one request can ask for (a few feed pages' worth). */
    public static final int MAX_DUE = 20;
    /** The 400 for a choice past the question's last option. */
    public static final String NO_SUCH_OPTION = "That option doesn't exist.";

    private static final ObjectMapper MAPPER = new ObjectMapper();

    // When a missed question is due (a is quiz_attempts, r its missed_question_schedule row, if it
    // was ever retried wrong). The Review tab's list and the feed's due list both use it, so they
    // always agree on what's due. Built from a constant, never from a request.
    private static final String DUE_AT = "coalesce(r.due_at, a.answered_at + make_interval(secs => "
            + ReviewSchedule.FIRST_REVIEW_AFTER.toSeconds() + "))";
    private static final String SCHEDULE_JOIN = """
            LEFT JOIN missed_question_schedule r
                   ON r.user_id = a.user_id AND r.youtube_id = a.youtube_id
                  AND r.question_index = a.question_index""";

    /**
     * The whole list: {@code total} is how many questions are in {@code topics}, {@code due} how
     * many of them are due for review now.
     */
    public record MissedQuestions(int total, int due, List<Topic> topics) {
    }

    /** {@code subject} is the parent topic's name, or null when the topic is itself a subject. */
    public record Topic(int topicId, String topic, String subject, List<Question> questions) {
    }

    /**
     * One missed question. Never has the answer or explanation: those only come back from a retry.
     * {@code dueAt} is when it's due for review (the same rule as {@link #due}), and {@code due}
     * says whether that's now, worked out by the database's clock so the browser's can't change it.
     * {@code type} tells the page how to show it (multiple choice, true/false, fill in the blank).
     */
    public record Question(String youtubeId, String videoTitle, String creator, int questionIndex,
                           StudyMaterial.Type type, String question, List<String> options, int yourChoice,
                           Instant missedAt, Instant dueAt, boolean due) {
    }

    /** One row of the list query, before it's grouped by topic. */
    record Row(int topicId, String topic, String subject, Question question) {
    }

    /** A question as stored in video_study, with its answer. Checkpoints (mastery/) read them the same way. */
    public record StoredQuestion(StudyMaterial.Type type, String question, List<String> options, int answerIndex,
                                 String explanation) {
    }

    /**
     * What a retry found. {@code cleared} is true when this retry took the question off the list;
     * otherwise {@code dueAt} is when it comes back for review (null when cleared).
     */
    public record Retry(boolean correct, int answerIndex, String explanation, boolean cleared, Instant dueAt) {
    }

    /**
     * A missed question that's due for review now. Like {@link Question}, never has the answer.
     * {@code misses} counts wrong retries so far (0 if it hasn't been retried).
     */
    public record DueQuestion(String youtubeId, String videoTitle, String creator, int questionIndex,
                              StudyMaterial.Type type, String question, List<String> options, int yourChoice,
                              Instant missedAt, int misses) {
    }

    private final DataSource dataSource;

    /** Wired up in App. */
    public MissedQuestionRepository(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    /**
     * The user's wrong first answers that aren't cleared yet, newest first, grouped by topic, each
     * with when it's due for review. Joining video_study leaves out answers whose quiz was deleted
     * (their youtube_id is NULL by then).
     */
    public MissedQuestions list(long userId) {
        String sql = """
                SELECT a.youtube_id, a.question_index, a.choice, a.answered_at,
                       v.title, v.channel_title, t.id AS topic_id, t.name AS topic, p.name AS subject,
                       s.questions -> a.question_index::int AS stored,
                       %1$s AS due_at, %1$s <= now() AS due
                FROM quiz_attempts a
                JOIN video_study s ON s.youtube_id = a.youtube_id
                JOIN videos v ON v.youtube_id = a.youtube_id
                JOIN topics t ON t.id = v.topic_id
                LEFT JOIN topics p ON p.id = t.parent_id
                %2$s
                WHERE a.user_id = ? AND NOT a.correct
                  AND a.question_index < jsonb_array_length(s.questions)
                  AND NOT EXISTS (SELECT 1 FROM missed_question_clears c
                                  WHERE c.user_id = a.user_id AND c.youtube_id = a.youtube_id
                                    AND c.question_index = a.question_index)
                ORDER BY a.answered_at DESC, a.id DESC
                LIMIT ?
                """.formatted(DUE_AT, SCHEDULE_JOIN);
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
                            rs.getInt("question_index"), stored.get().type(), stored.get().question(), stored.get().options(),
                            rs.getInt("choice"), rs.getObject("answered_at", OffsetDateTime.class).toInstant(),
                            rs.getObject("due_at", OffsetDateTime.class).toInstant(), rs.getBoolean("due"));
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
     *
     * @throws ApiException 400 when the question has no such option (2 or 3 on a true/false
     *         question): that's a bad request, not a wrong answer, so nothing is pushed back.
     */
    public Optional<Retry> retry(long userId, String youtubeId, int questionIndex, int choice) {
        return Database.inTransaction(dataSource, conn -> {
            Optional<StoredQuestion> stored = missedQuestion(conn, userId, youtubeId, questionIndex);
            if (stored.isEmpty()) {
                return Optional.empty();
            }
            StoredQuestion question = stored.get();
            if (choice >= question.options().size()) {
                throw ApiException.badRequest(NO_SUCH_OPTION);
            }
            boolean correct = choice == question.answerIndex();
            Instant dueAt = null;
            if (correct) {
                if (!insertClear(conn, userId, youtubeId, questionIndex)) {
                    return Optional.empty();
                }
                deleteSchedule(conn, userId, youtubeId, questionIndex);
            } else {
                Optional<Instant> pushed = pushBack(conn, userId, youtubeId, questionIndex);
                if (pushed.isEmpty()) {
                    return Optional.empty();
                }
                dueAt = pushed.get();
            }
            return Optional.of(new Retry(correct, question.answerIndex(), question.explanation(), correct, dueAt));
        });
    }

    /**
     * Up to {@code limit} of the user's missed questions that are due now: ones never retried once
     * the miss is {@link ReviewSchedule#FIRST_REVIEW_AFTER} old, and ones whose due_at has passed.
     * Oldest due first, but one per video before a second from any video, so a run of misses on one
     * quiz doesn't fill every Review card. Cleared, deleted and broken questions are left out like
     * in {@link #list}.
     */
    public List<DueQuestion> due(long userId, int limit) {
        String sql = """
                SELECT youtube_id, question_index, choice, answered_at, title, channel_title, stored, misses
                FROM (SELECT d.*, row_number() OVER (PARTITION BY d.youtube_id
                                                     ORDER BY d.due_at, d.question_index) AS turn
                      FROM (SELECT a.youtube_id, a.question_index, a.choice, a.answered_at,
                                   v.title, v.channel_title, s.questions -> a.question_index::int AS stored,
                                   coalesce(r.misses, 0) AS misses, %s AS due_at
                            FROM quiz_attempts a
                            JOIN video_study s ON s.youtube_id = a.youtube_id
                            JOIN videos v ON v.youtube_id = a.youtube_id
                            %s
                            WHERE a.user_id = ? AND NOT a.correct
                              AND a.question_index < jsonb_array_length(s.questions)
                              AND NOT EXISTS (SELECT 1 FROM missed_question_clears c
                                              WHERE c.user_id = a.user_id AND c.youtube_id = a.youtube_id
                                                AND c.question_index = a.question_index)) d
                      WHERE d.due_at <= now()) ranked
                ORDER BY turn, due_at, youtube_id, question_index
                LIMIT ?
                """.formatted(DUE_AT, SCHEDULE_JOIN);
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            ps.setInt(2, limit);
            List<DueQuestion> due = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Optional<StoredQuestion> stored = parse(rs.getString("stored"));
                    if (stored.isEmpty()) {
                        continue;
                    }
                    due.add(new DueQuestion(rs.getString("youtube_id"), rs.getString("title"), rs.getString("channel_title"),
                            rs.getInt("question_index"), stored.get().type(), stored.get().question(), stored.get().options(),
                            rs.getInt("choice"), rs.getObject("answered_at", OffsetDateTime.class).toInstant(),
                            rs.getInt("misses")));
                }
            }
            return due;
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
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
     * Counts a wrong retry and moves the question's next review out by {@link ReviewSchedule}.
     * The upsert takes the row lock, so parallel wrong retries each count once, one after the
     * other. The INSERT ... SELECT from video_study makes a quiz deleted mid-retry insert nothing
     * (empty) instead of failing on the foreign key.
     */
    private static Optional<Instant> pushBack(Connection conn, long userId, String youtubeId, int questionIndex)
            throws SQLException {
        // due_at starts at the first gap, which the schema's CHECK accepts; the real one is set below.
        String count = """
                INSERT INTO missed_question_schedule (user_id, youtube_id, question_index, misses, due_at, updated_at)
                SELECT ?, youtube_id, ?, 1, now() + make_interval(days => ?), now()
                FROM video_study WHERE youtube_id = ?
                ON CONFLICT (user_id, youtube_id, question_index) DO UPDATE
                SET misses = least(missed_question_schedule.misses + 1, ?), due_at = EXCLUDED.due_at, updated_at = now()
                RETURNING misses
                """;
        int misses;
        try (PreparedStatement ps = conn.prepareStatement(count)) {
            ps.setLong(1, userId);
            ps.setInt(2, questionIndex);
            ps.setInt(3, ReviewSchedule.daysUntilDue(1));
            ps.setString(4, youtubeId);
            ps.setInt(5, ReviewSchedule.MAX_MISSES);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                misses = rs.getInt(1);
            }
        }
        // The gap depends on the new count, which only the upsert knows, so it's set in a second
        // step while this transaction still holds the row.
        String schedule = """
                UPDATE missed_question_schedule SET due_at = now() + make_interval(days => ?)
                WHERE user_id = ? AND youtube_id = ? AND question_index = ?
                RETURNING due_at
                """;
        try (PreparedStatement ps = conn.prepareStatement(schedule)) {
            ps.setInt(1, ReviewSchedule.daysUntilDue(misses));
            ps.setLong(2, userId);
            ps.setString(3, youtubeId);
            ps.setInt(4, questionIndex);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return Optional.of(rs.getObject(1, OffsetDateTime.class).toInstant());
            }
        }
    }

    // A cleared question has nothing left to schedule.
    private static void deleteSchedule(Connection conn, long userId, String youtubeId, int questionIndex)
            throws SQLException {
        String sql = "DELETE FROM missed_question_schedule WHERE user_id = ? AND youtube_id = ? AND question_index = ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            ps.setString(2, youtubeId);
            ps.setInt(3, questionIndex);
            ps.executeUpdate();
        }
    }

    /**
     * Reads one stored question. StudyParser checked it before it was saved, but it's still LLM
     * output, so anything unexpected (missing, wrong JSON types, an unknown question type, the wrong
     * number of options for its type) is empty and that row is skipped rather than turning into a 500.
     * No "type" means multiple choice, like every quiz saved before types existed.
     */
    public static Optional<StoredQuestion> parse(String json) {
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
        JsonNode rawType = node.get("type");
        StudyMaterial.Type type;
        try {
            if (rawType != null && !rawType.isNull() && !rawType.isTextual()) {
                return Optional.empty();
            }
            type = StudyMaterial.Type.fromValue(rawType == null || rawType.isNull() ? null : rawType.textValue());
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
        JsonNode question = node.get("question");
        JsonNode options = node.get("options");
        JsonNode answer = node.get("answerIndex");
        JsonNode explanation = node.get("explanation");
        if (question == null || !question.isTextual()
                || options == null || !options.isArray() || options.size() != type.options()
                || answer == null || !answer.isIntegralNumber() || !answer.canConvertToInt()
                || answer.intValue() < 0 || answer.intValue() >= type.options()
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
        return Optional.of(new StoredQuestion(type, question.textValue(), List.copyOf(texts), answer.intValue(),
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
        int due = (int) rows.stream().filter(row -> row.question().due()).count();
        return new MissedQuestions(rows.size(), due, grouped);
    }
}
