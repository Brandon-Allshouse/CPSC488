package edu.cpsc488.brainfeed.mastery;

import edu.cpsc488.brainfeed.db.Database;
import edu.cpsc488.brainfeed.feed.FeedBoost;
import edu.cpsc488.brainfeed.review.MissedQuestionRepository;
import edu.cpsc488.brainfeed.review.MissedQuestionRepository.StoredQuestion;
import edu.cpsc488.brainfeed.study.StudyMaterial;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Random;

/**
 * Topic levels and checkpoints in the {@code topic_mastery}, {@code mastery_checkpoints} and
 * {@code mastery_checkpoint_questions} tables (R__schema.sql). Level 1 and the progress toward the
 * next checkpoint are read from {@code quiz_attempts}; only finished checkpoints are stored.
 *
 * <p>Checkpoint answers never touch {@code quiz_attempts}, points, streaks or the leaderboard.
 *
 * <p>A checkpoint is one of two kinds: {@code level} (from level L to L+1) or {@code placement} (a
 * test-out for a followed topic at level 0 or 1 that goes straight to level 2). Both share the
 * tables, the one-open rule, the daily limit and the answer path.
 *
 * <p>Every method that changes something runs in one transaction that first locks the user's row
 * ({@code FOR NO KEY UPDATE}), so one user's starts and answers take turns: a double click can't
 * open two checkpoints or answer one question twice. The partial unique index on open checkpoints
 * backs that up.
 */
public class MasteryRepository {

    /** mastery_checkpoints.kind of a checkpoint between two levels. */
    public static final String LEVEL = "level";
    /** mastery_checkpoints.kind of a placement. */
    public static final String PLACEMENT = "placement";

    /** The user's checkpoint that's still open. {@code kind} is {@link #LEVEL} or {@link #PLACEMENT}. */
    public record OpenCheckpoint(long id, int topicId, String topic, String kind, int fromLevel, Instant expiresAt) {
    }

    /**
     * Every topic the user has a level in, in topic id order (seeded topics are in learning order),
     * the open checkpoint, and the followed topics a placement is offered in.
     */
    public record Overview(List<TopicProgress> topics, OpenCheckpoint open, List<Placement> placements) {
    }

    /** An answer already given in a checkpoint, with what the server said about it. */
    public record Answer(int choice, boolean correct, int answerIndex, String explanation) {
    }

    /**
     * One checkpoint question and the video its quiz belongs to. {@code answer} is null until
     * answered, so the right option stays on the server. {@code type} says how the page shows it.
     */
    public record Question(int position, String youtubeId, String videoTitle, StudyMaterial.Type type, String question,
                           List<String> options, Answer answer) {
    }

    /** A checkpoint as the page needs it. The questions left out were dropped (their quiz is gone). */
    public record Checkpoint(long id, int topicId, String topic, String kind, int fromLevel, Instant expiresAt,
                             List<Question> questions) {
    }

    /** How a finished checkpoint ended. */
    public enum Outcome {
        PASSED, FAILED, EXPIRED, VOID;

        /** The value stored in mastery_checkpoints.result. */
        String value() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /** Where a checkpoint stands: questions still in it, how many answered and right. */
    public record Progress(int total, int answered, int right) {
    }

    /** Why a start was refused. */
    public enum Refusal {
        /** No level in that topic (never answered right there, or no such topic); for a placement, not a followed topic. */
        NOT_FOUND,
        /**
         * Locked, waiting after a fail, at the top level, too few questions, or another checkpoint is
         * open; for a placement also already past level 1 or one started in the last day.
         */
        NOT_NOW,
        /** {@link MasteryRules#STARTS_PER_DAY} checkpoints started in the last 24 hours. */
        DAILY_LIMIT
    }

    /** What starting a checkpoint did. Exactly one of {@code checkpoint} and {@code refusal} is set. */
    public record Start(Checkpoint checkpoint, boolean resumed, Refusal refusal, String message) {
        static Start started(Checkpoint checkpoint, boolean resumed) {
            return new Start(checkpoint, resumed, null, null);
        }

        static Start refused(Refusal refusal, String message) {
            return new Start(null, false, refusal, message);
        }
    }

    /** Why an answer wasn't taken. */
    public enum AnswerRefusal {
        /** Not the caller's, doesn't exist, finished or out of time: one answer for all. */
        NOT_OPEN,
        ALREADY_ANSWERED,
        /** The question has no such option: 2 or 3 on a true/false question. Nothing is saved. */
        NO_SUCH_OPTION
    }

    /**
     * What an answer did. {@code dropped} means the question was taken out (its quiz was rewritten
     * or deleted) and nothing was graded; then {@code answer} is null. {@code outcome} is set once
     * the checkpoint is over; {@code level} is the topic's level after this answer.
     */
    public record Answered(boolean dropped, Answer answer, Progress progress, Outcome outcome, int level,
                           AnswerRefusal refusal) {
        static Answered refused(AnswerRefusal refusal) {
            return new Answered(false, null, null, null, 0, refusal);
        }
    }

    /** An open checkpoint row, locked for this transaction. */
    private record Row(long id, int topicId, String topic, String kind, int fromLevel, Instant expiresAt) {
        boolean placement() {
            return PLACEMENT.equals(kind);
        }

        // The level a pass leads to: the next one, or straight to 2 for a placement.
        int toLevel() {
            return placement() ? Math.max(fromLevel, MasteryRules.PLACEMENT_LEVEL) : fromLevel + 1;
        }
    }

    private final DataSource dataSource;
    // Placements draw at random, so the user can't predict or steer which questions come up.
    private final Random random;

    /** Wired up in App. */
    public MasteryRepository(DataSource dataSource) {
        this(dataSource, new SecureRandom());
    }

    /** Lets tests fix the placement draw. */
    MasteryRepository(DataSource dataSource, Random random) {
        this.dataSource = dataSource;
        this.random = random;
    }

    /**
     * Every topic the user has a level in, their open checkpoint and the placements on offer. A
     * checkpoint whose time ran out is closed first, so a failed one's wait shows straight away.
     * Placements are listed for followed topics at level 0 or 1 with at least one quiz.
     */
    public Overview overview(long userId, Instant now) {
        return Database.inTransaction(dataSource, conn -> {
            lockUser(conn, userId);
            Optional<Row> open = openCheckpoint(conn, userId);
            if (open.isPresent() && settle(conn, open.get(), now).outcome() != null) {
                open = Optional.empty();
            }
            Integer openLevelTopic = open.filter(r -> !r.placement()).map(Row::topicId).orElse(null);
            Integer openPlacementTopic = open.filter(Row::placement).map(Row::topicId).orElse(null);
            List<TopicProgress> topics = new ArrayList<>();
            Map<Integer, Integer> levels = new HashMap<>();
            for (TopicProgress.Row row : topicRows(conn, userId)) {
                TopicProgress progress = TopicProgress.of(row, openLevelTopic, now);
                topics.add(progress);
                levels.put(progress.topicId(), progress.level());
            }
            List<Placement> placements = new ArrayList<>();
            for (Placement.Row row : placementRows(conn, userId, levels)) {
                if (row.level() <= MasteryRules.PLACEMENT_MAX_FROM_LEVEL && row.quizVideos() > 0) {
                    placements.add(Placement.of(row, openPlacementTopic, now));
                }
            }
            return new Overview(List.copyOf(topics), open
                    .map(r -> new OpenCheckpoint(r.id(), r.topicId(), r.topic(), r.kind(), r.fromLevel(), r.expiresAt()))
                    .orElse(null), List.copyOf(placements));
        });
    }

    /**
     * Starts the next checkpoint in a topic, or gives back the open one if it's for this topic. The
     * questions come only from the topic's videos the user has answered before (see
     * {@link MasteryRules#pick}).
     */
    public Start start(long userId, int topicId, Instant now) {
        return Database.inTransaction(dataSource, conn -> {
            lockUser(conn, userId);
            Optional<Start> resumed = resumeOrRefuse(conn, userId, topicId, LEVEL, now);
            if (resumed.isPresent()) {
                return resumed.get();
            }

            Optional<TopicProgress.Row> found = topicRows(conn, userId).stream()
                    .filter(r -> r.topicId() == topicId).findFirst();
            if (found.isEmpty()) {
                return Start.refused(Refusal.NOT_FOUND, null);
            }
            TopicProgress progress = TopicProgress.of(found.get(), null, now);
            if (!progress.ready()) {
                return Start.refused(Refusal.NOT_NOW, progress.hint());
            }
            if (startedSince(conn, userId, now.minus(Duration.ofDays(1))) >= MasteryRules.STARTS_PER_DAY) {
                return Start.refused(Refusal.DAILY_LIMIT, null);
            }
            List<MasteryRules.Pick> picks = MasteryRules.pick(candidates(conn, userId, topicId));
            if (picks.isEmpty()) {
                return Start.refused(Refusal.NOT_NOW, TopicProgress.needsVideosHint(progress.topic()));
            }
            Row row = insert(conn, userId, topicId, progress.topic(), LEVEL, progress.level(), now, picks);
            return Start.started(load(conn, row), false);
        });
    }

    /**
     * Starts a placement in a followed topic where the user is at level 0 or 1, or gives back the
     * open one for that topic. The questions come from any quizzes of the topic's videos (see
     * {@link MasteryRules#pickPlacement}). One a day per topic, counted from when it started,
     * whatever the result; it also counts toward the 10 starts a day.
     */
    public Start startPlacement(long userId, int topicId, Instant now) {
        return Database.inTransaction(dataSource, conn -> {
            lockUser(conn, userId);
            Optional<Start> resumed = resumeOrRefuse(conn, userId, topicId, PLACEMENT, now);
            if (resumed.isPresent()) {
                return resumed.get();
            }

            Map<Integer, Integer> levels = new HashMap<>();
            for (TopicProgress.Row row : topicRows(conn, userId)) {
                levels.put(row.topicId(), TopicProgress.of(row, null, now).level());
            }
            Optional<Placement.Row> found = placementRows(conn, userId, levels).stream()
                    .filter(r -> r.topicId() == topicId).findFirst();
            if (found.isEmpty()) {
                return Start.refused(Refusal.NOT_FOUND, null);
            }
            Placement.Row row = found.get();
            if (row.level() > MasteryRules.PLACEMENT_MAX_FROM_LEVEL) {
                return Start.refused(Refusal.NOT_NOW, "You're already at level " + row.level() + " in " + row.topic()
                        + ", so there's nothing to place out of. Keep going with its checkpoints.");
            }
            Placement placement = Placement.of(row, null, now);
            if (!placement.ready()) {
                return Start.refused(Refusal.NOT_NOW, placement.hint());
            }
            if (startedSince(conn, userId, now.minus(Duration.ofDays(1))) >= MasteryRules.STARTS_PER_DAY) {
                return Start.refused(Refusal.DAILY_LIMIT, null);
            }
            List<MasteryRules.Pick> picks = MasteryRules.pickPlacement(placementCandidates(conn, userId, topicId), random);
            if (picks.isEmpty()) {
                return Start.refused(Refusal.NOT_NOW, Placement.needsVideosHint(row.topic(), row.quizVideos()));
            }
            Row inserted = insert(conn, userId, topicId, row.topic(), PLACEMENT, row.level(), now, picks);
            return Start.started(load(conn, inserted), false);
        });
    }

    /**
     * The open checkpoint, if any, decides first: the same topic and kind picks it up again, anything
     * else waits for it. Empty when nothing is open (one that ran out is closed here).
     */
    private static Optional<Start> resumeOrRefuse(Connection conn, long userId, int topicId, String kind, Instant now)
            throws SQLException {
        Optional<Row> open = openCheckpoint(conn, userId);
        if (open.isEmpty() || settle(conn, open.get(), now).outcome() != null) {
            return Optional.empty();
        }
        Row row = open.get();
        if (row.topicId() == topicId && row.kind().equals(kind)) {
            return Optional.of(Start.started(load(conn, row), true));
        }
        String what = row.placement() ? " placement" : " checkpoint";
        return Optional.of(Start.refused(Refusal.NOT_NOW, "Finish your " + row.topic() + what + " first. It closes in "
                + MasteryRules.minutes(MasteryRules.minutesLeft(row.expiresAt(), now)) + "."));
    }

    /**
     * Checks one answer in the user's open checkpoint against the saved quiz. Once every question
     * left is answered (or the time is up) the checkpoint is graded: a pass raises the level, a fail
     * starts the wait.
     */
    public Answered answer(long userId, long checkpointId, int position, int choice, Instant now) {
        return Database.inTransaction(dataSource, conn -> {
            lockUser(conn, userId);
            Optional<Row> found = lockCheckpoint(conn, userId, checkpointId);
            if (found.isEmpty()) {
                return Answered.refused(AnswerRefusal.NOT_OPEN);
            }
            Row row = found.get();
            if (!now.isBefore(row.expiresAt())) {
                settle(conn, row, now);
                return Answered.refused(AnswerRefusal.NOT_OPEN);
            }

            Optional<StoredQuestion> stored = Optional.empty();
            boolean exists = false;
            String sql = """
                    SELECT q.choice, s.questions -> q.question_index::int AS stored
                    FROM mastery_checkpoint_questions q
                    JOIN video_study s ON s.youtube_id = q.youtube_id
                    WHERE q.checkpoint_id = ? AND q.position = ?
                    """;
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setLong(1, checkpointId);
                ps.setInt(2, position);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        exists = true;
                        if (rs.getObject("choice") != null) {
                            return Answered.refused(AnswerRefusal.ALREADY_ANSWERED);
                        }
                        stored = MissedQuestionRepository.parse(rs.getString("stored"));
                    }
                }
            }
            if (stored.isPresent() && choice >= stored.get().options().size()) {
                // 2 or 3 on a true/false question: the request is wrong, not the question, so it
                // stays open to be answered properly.
                return Answered.refused(AnswerRefusal.NO_SUCH_OPTION);
            }
            if (exists && stored.isEmpty()) {
                // The stored question no longer reads as one (only possible if the quiz changed under
                // us): drop it like a deleted quiz rather than grade against something broken.
                deleteQuestion(conn, checkpointId, position);
                stored = Optional.empty();
            }
            if (stored.isEmpty()) {
                Settled settled = settle(conn, row, now);
                return new Answered(true, null, settled.progress(), settled.outcome(),
                        levelAfter(row, settled.outcome()), null);
            }

            StoredQuestion question = stored.get();
            boolean correct = choice == question.answerIndex();
            try (PreparedStatement ps = conn.prepareStatement("""
                    UPDATE mastery_checkpoint_questions SET choice = ?, correct = ?, answered_at = ?
                    WHERE checkpoint_id = ? AND position = ? AND choice IS NULL
                    """)) {
                ps.setInt(1, choice);
                ps.setBoolean(2, correct);
                ps.setObject(3, utc(now));
                ps.setLong(4, checkpointId);
                ps.setInt(5, position);
                ps.executeUpdate();
            }
            Settled settled = settle(conn, row, now);
            return new Answered(false, new Answer(choice, correct, question.answerIndex(), question.explanation()),
                    settled.progress(), settled.outcome(), levelAfter(row, settled.outcome()), null);
        });
    }

    private static int levelAfter(Row row, Outcome outcome) {
        return outcome == Outcome.PASSED ? row.toLevel() : row.fromLevel();
    }

    /** Row-locks the user until commit, so their mastery changes happen one at a time. */
    private static void lockUser(Connection conn, long userId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("SELECT 1 FROM users WHERE id = ? FOR NO KEY UPDATE")) {
            ps.setLong(1, userId);
            ps.executeQuery().close();
        }
    }

    private static final String CHECKPOINT_COLUMNS = """
            SELECT c.id, c.topic_id, t.name, c.kind, c.from_level, c.expires_at
            FROM mastery_checkpoints c JOIN topics t ON t.id = c.topic_id
            """;

    private static Optional<Row> openCheckpoint(Connection conn, long userId) throws SQLException {
        String sql = CHECKPOINT_COLUMNS + " WHERE c.user_id = ? AND c.finished_at IS NULL FOR UPDATE OF c";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            return readCheckpoint(ps);
        }
    }

    // Filtering on user_id is the IDOR check: someone else's id finds nothing, same as a made-up one.
    private static Optional<Row> lockCheckpoint(Connection conn, long userId, long checkpointId) throws SQLException {
        String sql = CHECKPOINT_COLUMNS + " WHERE c.id = ? AND c.user_id = ? AND c.finished_at IS NULL FOR UPDATE OF c";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, checkpointId);
            ps.setLong(2, userId);
            return readCheckpoint(ps);
        }
    }

    private static Optional<Row> readCheckpoint(PreparedStatement ps) throws SQLException {
        try (ResultSet rs = ps.executeQuery()) {
            if (!rs.next()) {
                return Optional.empty();
            }
            return Optional.of(new Row(rs.getLong(1), rs.getInt(2), rs.getString(3), rs.getString(4), rs.getInt(5),
                    instant(rs, 6)));
        }
    }

    /** Progress so far, and how it ended if it just did. */
    private record Settled(Progress progress, Outcome outcome) {
    }

    /**
     * Grades the checkpoint if it's over: every question left answered, none left at all (all
     * dropped: no result either way), or out of time (unanswered ones count as wrong; one with no
     * answers at all just closes, with no wait). Then stores the result: a pass raises the level, a
     * fail starts the hour's wait. A failed placement leaves the topic as it was: its own wait is the
     * day between placements, counted from mastery_checkpoints.
     */
    private static Settled settle(Connection conn, Row row, Instant now) throws SQLException {
        int total;
        int answered;
        int right;
        try (PreparedStatement ps = conn.prepareStatement("""
                SELECT count(*), count(choice), count(*) FILTER (WHERE correct)
                FROM mastery_checkpoint_questions WHERE checkpoint_id = ?
                """)) {
            ps.setLong(1, row.id());
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                total = rs.getInt(1);
                answered = rs.getInt(2);
                right = rs.getInt(3);
            }
        }
        Progress progress = new Progress(total, answered, right);
        boolean timeUp = !now.isBefore(row.expiresAt());
        Outcome outcome;
        if (total == 0) {
            outcome = Outcome.VOID;
        } else if (answered == total || (timeUp && answered > 0)) {
            outcome = MasteryRules.passed(total, total - right) ? Outcome.PASSED : Outcome.FAILED;
        } else if (timeUp) {
            outcome = Outcome.EXPIRED;
        } else {
            return new Settled(progress, null);
        }

        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE mastery_checkpoints SET finished_at = ?, result = ? WHERE id = ?")) {
            ps.setObject(1, utc(now));
            ps.setString(2, outcome.value());
            ps.setLong(3, row.id());
            ps.executeUpdate();
        }
        if (outcome == Outcome.PASSED) {
            raiseLevel(conn, row, now);
        } else if (outcome == Outcome.FAILED && !row.placement()) {
            // The wait starts when it ended: now, or when the time ran out if that came first.
            recordFail(conn, row, timeUp ? row.expiresAt() : now);
        }
        return new Settled(progress, outcome);
    }

    // GREATEST, so a level can only go up, even if something ever ran this twice (or a placement
    // passed somehow lands on a topic already past level 2).
    private static void raiseLevel(Connection conn, Row row, Instant now) throws SQLException {
        String sql = """
                INSERT INTO topic_mastery (user_id, topic_id, level, level_reached_at)
                SELECT user_id, topic_id, ?, ? FROM mastery_checkpoints WHERE id = ?
                ON CONFLICT (user_id, topic_id) DO UPDATE SET
                    level = GREATEST(topic_mastery.level, EXCLUDED.level),
                    level_reached_at = CASE WHEN EXCLUDED.level > topic_mastery.level
                                            THEN EXCLUDED.level_reached_at ELSE topic_mastery.level_reached_at END,
                    last_failed_at = NULL
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, Math.min(MasteryRules.MAX_LEVEL, row.toLevel()));
            ps.setObject(2, utc(now));
            ps.setLong(3, row.id());
            ps.executeUpdate();
        }
    }

    // A fail at level 1 is the first stored row for the topic, so it also stores when level 1 was
    // reached (the first right answer), keeping the count toward the checkpoint where it was.
    private static void recordFail(Connection conn, Row row, Instant failedAt) throws SQLException {
        String sql = """
                INSERT INTO topic_mastery (user_id, topic_id, level, level_reached_at, last_failed_at)
                SELECT c.user_id, c.topic_id, c.from_level,
                       COALESCE((SELECT min(a.answered_at) FROM quiz_attempts a JOIN videos v ON v.youtube_id = a.youtube_id
                                 WHERE a.user_id = c.user_id AND v.topic_id = c.topic_id AND a.correct), c.started_at),
                       ?
                FROM mastery_checkpoints c WHERE c.id = ?
                ON CONFLICT (user_id, topic_id) DO UPDATE SET last_failed_at = EXCLUDED.last_failed_at
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setObject(1, utc(failedAt));
            ps.setLong(2, row.id());
            ps.executeUpdate();
        }
    }

    private static void deleteQuestion(Connection conn, long checkpointId, int position) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "DELETE FROM mastery_checkpoint_questions WHERE checkpoint_id = ? AND position = ?")) {
            ps.setLong(1, checkpointId);
            ps.setInt(2, position);
            ps.executeUpdate();
        }
    }

    /**
     * What the database knows about each topic the user has a level in: a right first answer there,
     * or a stored level. Answers whose quiz was deleted are detached from their video (youtube_id
     * NULL), so they no longer count toward a topic; stored levels stay.
     */
    static List<TopicProgress.Row> topicRows(Connection conn, long userId) throws SQLException {
        String sql = """
                WITH answered AS (
                    SELECT v.topic_id,
                           min(a.answered_at) FILTER (WHERE a.correct) AS first_right_at,
                           max(a.answered_at) FILTER (WHERE a.correct) AS last_right_at,
                           count(DISTINCT a.youtube_id) FILTER (WHERE a.correct) AS videos_right
                    FROM quiz_attempts a JOIN videos v ON v.youtube_id = a.youtube_id
                    WHERE a.user_id = ?
                    GROUP BY v.topic_id
                ), quizzes AS (
                    SELECT v.topic_id, count(*) AS videos, sum(jsonb_array_length(s.questions)) AS questions
                    FROM videos v JOIN video_study s ON s.youtube_id = v.youtube_id
                    WHERE EXISTS (SELECT 1 FROM quiz_attempts x WHERE x.user_id = ? AND x.youtube_id = v.youtube_id)
                    GROUP BY v.topic_id
                )
                SELECT t.id, t.name, p.id AS parent_id, p.name AS parent_name, g.id AS grand_id, g.name AS grand_name,
                       a.first_right_at, a.last_right_at, COALESCE(a.videos_right, 0) AS videos_right,
                       m.level, m.level_reached_at, m.last_failed_at,
                       COALESCE(q.videos, 0) AS quiz_videos, COALESCE(q.questions, 0) AS quiz_questions,
                       (SELECT count(*) FROM quiz_attempts r JOIN videos rv ON rv.youtube_id = r.youtube_id
                        WHERE r.user_id = ? AND rv.topic_id = t.id AND r.correct
                          AND r.answered_at >= COALESCE(m.level_reached_at, a.first_right_at)) AS right_since
                FROM topics t
                LEFT JOIN answered a ON a.topic_id = t.id
                LEFT JOIN topic_mastery m ON m.user_id = ? AND m.topic_id = t.id
                LEFT JOIN quizzes q ON q.topic_id = t.id
                LEFT JOIN topics p ON p.id = t.parent_id
                LEFT JOIN topics g ON g.id = p.parent_id
                WHERE a.first_right_at IS NOT NULL OR m.user_id IS NOT NULL
                ORDER BY t.id
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (int i = 1; i <= 4; i++) {
                ps.setLong(i, userId);
            }
            List<TopicProgress.Row> rows = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    rows.add(new TopicProgress.Row(rs.getInt("id"), rs.getString("name"),
                            (Integer) rs.getObject("parent_id"), rs.getString("parent_name"),
                            (Integer) rs.getObject("grand_id"), rs.getString("grand_name"),
                            instant(rs, "first_right_at"), instant(rs, "last_right_at"), rs.getInt("videos_right"),
                            rs.getObject("level") == null ? null : rs.getInt("level"),
                            instant(rs, "level_reached_at"), instant(rs, "last_failed_at"),
                            rs.getInt("quiz_videos"), rs.getInt("quiz_questions"), rs.getInt("right_since")));
                }
            }
            return rows;
        }
    }

    /**
     * Every question of the topic's quizzes that the user has answered at least one question of,
     * with how they did on it. A stored question that doesn't read as one is left out.
     */
    static List<MasteryRules.Candidate> candidates(Connection conn, long userId, int topicId) throws SQLException {
        String sql = """
                SELECT s.youtube_id, (q.n - 1)::int AS question_index, q.value AS stored, a.correct, a.answered_at,
                       EXISTS (SELECT 1 FROM missed_question_clears c
                               WHERE c.user_id = ? AND c.youtube_id = s.youtube_id AND c.question_index = q.n - 1) AS cleared
                FROM videos v
                JOIN video_study s ON s.youtube_id = v.youtube_id
                CROSS JOIN LATERAL jsonb_array_elements(s.questions) WITH ORDINALITY AS q(value, n)
                LEFT JOIN quiz_attempts a ON a.user_id = ? AND a.youtube_id = s.youtube_id AND a.question_index = q.n - 1
                WHERE v.topic_id = ?
                  AND EXISTS (SELECT 1 FROM quiz_attempts x WHERE x.user_id = ? AND x.youtube_id = v.youtube_id)
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            ps.setLong(2, userId);
            ps.setInt(3, topicId);
            ps.setLong(4, userId);
            List<MasteryRules.Candidate> candidates = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    if (MissedQuestionRepository.parse(rs.getString("stored")).isEmpty()) {
                        continue;
                    }
                    Instant answeredAt = instant(rs, "answered_at");
                    int priority;
                    if (answeredAt == null) {
                        priority = 2;
                    } else if (!rs.getBoolean("correct") && !rs.getBoolean("cleared")) {
                        priority = 0;
                    } else {
                        priority = 1;
                    }
                    candidates.add(new MasteryRules.Candidate(rs.getString("youtube_id"), rs.getInt("question_index"),
                            priority, answeredAt));
                }
            }
            return candidates;
        }
    }

    /**
     * The topics the user follows, with everything under them two levels down like the feed, that
     * they may see (listed, or followed themselves: someone else's typed topic still waiting for its
     * review never shows). With how many quizzes each topic's videos have (anyone's: a placement
     * draws from all of them) and when the user last started a placement there. {@code levels} is
     * the user's level per topic (from {@link #topicRows}); missing means 0.
     */
    static List<Placement.Row> placementRows(Connection conn, long userId, Map<Integer, Integer> levels)
            throws SQLException {
        String sql = """
                WITH followed AS (
                    SELECT t.id FROM topics t LEFT JOIN topics p ON p.id = t.parent_id
                    WHERE (t.id IN (SELECT topic_id FROM user_interests WHERE user_id = ?)
                           OR t.parent_id IN (SELECT topic_id FROM user_interests WHERE user_id = ?)
                           OR p.parent_id IN (SELECT topic_id FROM user_interests WHERE user_id = ?))
                      AND (t.listed OR EXISTS (SELECT 1 FROM user_interests ui WHERE ui.user_id = ? AND ui.topic_id = t.id))
                ), quizzes AS (
                    SELECT v.topic_id, count(*) AS videos, sum(jsonb_array_length(s.questions)) AS questions
                    FROM followed f
                    JOIN videos v ON v.topic_id = f.id
                    JOIN video_study s ON s.youtube_id = v.youtube_id
                    GROUP BY v.topic_id
                ), placements AS (
                    SELECT topic_id, max(started_at) AS last_started_at
                    FROM mastery_checkpoints WHERE user_id = ? AND kind = 'placement'
                    GROUP BY topic_id
                )
                SELECT t.id, t.name, p.id AS parent_id, p.name AS parent_name, g.id AS grand_id, g.name AS grand_name,
                       COALESCE(q.videos, 0) AS quiz_videos, COALESCE(q.questions, 0) AS quiz_questions,
                       pl.last_started_at
                FROM followed f
                JOIN topics t ON t.id = f.id
                LEFT JOIN topics p ON p.id = t.parent_id
                LEFT JOIN topics g ON g.id = p.parent_id
                LEFT JOIN quizzes q ON q.topic_id = t.id
                LEFT JOIN placements pl ON pl.topic_id = t.id
                ORDER BY t.id
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (int i = 1; i <= 5; i++) {
                ps.setLong(i, userId);
            }
            List<Placement.Row> rows = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    int topicId = rs.getInt("id");
                    rows.add(new Placement.Row(topicId, rs.getString("name"),
                            (Integer) rs.getObject("parent_id"), rs.getString("parent_name"),
                            (Integer) rs.getObject("grand_id"), rs.getString("grand_name"),
                            levels.getOrDefault(topicId, 0), rs.getInt("quiz_videos"), rs.getInt("quiz_questions"),
                            instant(rs, "last_started_at")));
                }
            }
            return rows;
        }
    }

    /**
     * Every question of every quiz in the topic, marked seen (priority 1) when the user has answered
     * it under its video or had it in an earlier checkpoint, else 0. A stored question that doesn't
     * read as one is left out.
     */
    static List<MasteryRules.Candidate> placementCandidates(Connection conn, long userId, int topicId) throws SQLException {
        String sql = """
                SELECT s.youtube_id, (q.n - 1)::int AS question_index, q.value AS stored,
                       EXISTS (SELECT 1 FROM quiz_attempts a
                               WHERE a.user_id = ? AND a.youtube_id = s.youtube_id AND a.question_index = q.n - 1)
                       OR EXISTS (SELECT 1 FROM mastery_checkpoint_questions cq
                                  JOIN mastery_checkpoints c ON c.id = cq.checkpoint_id
                                  WHERE c.user_id = ? AND cq.youtube_id = s.youtube_id AND cq.question_index = q.n - 1) AS seen
                FROM videos v
                JOIN video_study s ON s.youtube_id = v.youtube_id
                CROSS JOIN LATERAL jsonb_array_elements(s.questions) WITH ORDINALITY AS q(value, n)
                WHERE v.topic_id = ?
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            ps.setLong(2, userId);
            ps.setInt(3, topicId);
            List<MasteryRules.Candidate> candidates = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    if (MissedQuestionRepository.parse(rs.getString("stored")).isEmpty()) {
                        continue;
                    }
                    candidates.add(new MasteryRules.Candidate(rs.getString("youtube_id"), rs.getInt("question_index"),
                            rs.getBoolean("seen") ? 1 : 0, null));
                }
            }
            return candidates;
        }
    }

    /**
     * The topics a signed-in user's feed brings forward a little ({@link FeedBoosts}), from their
     * mastery as it was at {@code asOf}: only answers and passes up to then count. Every feed page
     * of one visit uses the same {@code asOf}, so answering quizzes while scrolling doesn't change
     * the order of the pages still to come. Read-only and without the user lock, since the feed
     * only reads. The wait after a fail doesn't matter here (it ends within the hour).
     *
     * <p>A level reached after {@code asOf} is replaced by the one before it, read from the passed
     * checkpoints (a placement leads to 2, any other to from_level + 1) or, without one, level 1.
     */
    public List<FeedBoost> feedBoosts(long userId, Instant asOf) {
        String sql = """
                WITH answered AS (
                    SELECT v.topic_id,
                           min(a.answered_at) FILTER (WHERE a.correct) AS first_right_at,
                           max(a.answered_at) FILTER (WHERE a.correct) AS last_right_at,
                           count(DISTINCT a.youtube_id) FILTER (WHERE a.correct) AS videos_right
                    FROM quiz_attempts a JOIN videos v ON v.youtube_id = a.youtube_id
                    WHERE a.user_id = ? AND a.answered_at <= ?
                    GROUP BY v.topic_id
                ), quizzes AS (
                    SELECT v.topic_id, count(*) AS videos, sum(jsonb_array_length(s.questions)) AS questions
                    FROM (SELECT DISTINCT youtube_id FROM quiz_attempts WHERE user_id = ? AND answered_at <= ?) x
                    JOIN videos v ON v.youtube_id = x.youtube_id
                    JOIN video_study s ON s.youtube_id = x.youtube_id
                    GROUP BY v.topic_id
                ), passed AS (
                    SELECT topic_id, max(CASE WHEN kind = 'placement' THEN 2 ELSE from_level + 1 END) AS level,
                           max(finished_at) AS reached_at
                    FROM mastery_checkpoints
                    WHERE user_id = ? AND result = 'passed' AND finished_at <= ?
                    GROUP BY topic_id
                ), levels AS (
                    SELECT COALESCE(m.topic_id, p.topic_id) AS topic_id,
                           CASE WHEN m.level_reached_at <= ? THEN m.level ELSE p.level END AS level,
                           CASE WHEN m.level_reached_at <= ? THEN m.level_reached_at ELSE p.reached_at END AS reached_at
                    FROM (SELECT * FROM topic_mastery WHERE user_id = ?) m
                    FULL JOIN passed p ON p.topic_id = m.topic_id
                )
                SELECT t.id, t.name, a.first_right_at, a.last_right_at, COALESCE(a.videos_right, 0) AS videos_right,
                       l.level, l.reached_at, COALESCE(q.videos, 0) AS quiz_videos, COALESCE(q.questions, 0) AS quiz_questions,
                       (SELECT count(*) FROM quiz_attempts r JOIN videos rv ON rv.youtube_id = r.youtube_id
                        WHERE r.user_id = ? AND rv.topic_id = t.id AND r.correct AND r.answered_at <= ?
                          AND r.answered_at >= COALESCE(l.reached_at, a.first_right_at)) AS right_since
                FROM topics t
                LEFT JOIN answered a ON a.topic_id = t.id
                LEFT JOIN levels l ON l.topic_id = t.id
                LEFT JOIN quizzes q ON q.topic_id = t.id
                WHERE a.first_right_at IS NOT NULL OR l.level IS NOT NULL
                ORDER BY t.id
                """;
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            OffsetDateTime at = utc(asOf);
            ps.setLong(1, userId);
            ps.setObject(2, at);
            ps.setLong(3, userId);
            ps.setObject(4, at);
            ps.setLong(5, userId);
            ps.setObject(6, at);
            ps.setObject(7, at);
            ps.setObject(8, at);
            ps.setLong(9, userId);
            ps.setLong(10, userId);
            ps.setObject(11, at);
            List<FeedBoost> boosts = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    TopicProgress.Row row = new TopicProgress.Row(rs.getInt("id"), rs.getString("name"), null, null, null, null,
                            instant(rs, "first_right_at"), instant(rs, "last_right_at"), rs.getInt("videos_right"),
                            rs.getObject("level") == null ? null : rs.getInt("level"), instant(rs, "reached_at"), null,
                            rs.getInt("quiz_videos"), rs.getInt("quiz_questions"), rs.getInt("right_since"));
                    FeedBoosts.of(TopicProgress.of(row, null, asOf)).ifPresent(boosts::add);
                }
            }
            return boosts;
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    private static int startedSince(Connection conn, long userId, Instant since) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT count(*) FROM mastery_checkpoints WHERE user_id = ? AND started_at > ?")) {
            ps.setLong(1, userId);
            ps.setObject(2, utc(since));
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getInt(1);
            }
        }
    }

    // Questions go in with INSERT ... SELECT from video_study, so one whose quiz was deleted a
    // moment ago is skipped instead of failing on the foreign key; the grading copes with fewer.
    private static Row insert(Connection conn, long userId, int topicId, String topic, String kind, int level,
                              Instant now, List<MasteryRules.Pick> picks) throws SQLException {
        Instant expiresAt = now.plus(MasteryRules.CHECKPOINT_TIME);
        long id;
        try (PreparedStatement ps = conn.prepareStatement("""
                INSERT INTO mastery_checkpoints (user_id, topic_id, kind, from_level, started_at, expires_at)
                VALUES (?, ?, ?, ?, ?, ?) RETURNING id
                """)) {
            ps.setLong(1, userId);
            ps.setInt(2, topicId);
            ps.setString(3, kind);
            ps.setInt(4, level);
            ps.setObject(5, utc(now));
            ps.setObject(6, utc(expiresAt));
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                id = rs.getLong(1);
            }
        }
        try (PreparedStatement ps = conn.prepareStatement("""
                INSERT INTO mastery_checkpoint_questions (checkpoint_id, position, youtube_id, question_index)
                SELECT ?, ?, youtube_id, ? FROM video_study WHERE youtube_id = ?
                """)) {
            for (int position = 0; position < picks.size(); position++) {
                ps.setLong(1, id);
                ps.setInt(2, position);
                ps.setInt(3, picks.get(position).questionIndex());
                ps.setString(4, picks.get(position).youtubeId());
                ps.addBatch();
            }
            ps.executeBatch();
        }
        return new Row(id, topicId, topic, kind, level, expiresAt);
    }

    /** The checkpoint's questions in order, with the answers already given. */
    private static Checkpoint load(Connection conn, Row row) throws SQLException {
        String sql = """
                SELECT q.position, q.youtube_id, v.title, q.choice, q.correct,
                       s.questions -> q.question_index::int AS stored
                FROM mastery_checkpoint_questions q
                JOIN video_study s ON s.youtube_id = q.youtube_id
                JOIN videos v ON v.youtube_id = q.youtube_id
                WHERE q.checkpoint_id = ?
                ORDER BY q.position
                """;
        List<Question> questions = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, row.id());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Optional<StoredQuestion> stored = MissedQuestionRepository.parse(rs.getString("stored"));
                    if (stored.isEmpty()) {
                        continue;
                    }
                    StoredQuestion q = stored.get();
                    Answer answer = rs.getObject("choice") == null ? null
                            : new Answer(rs.getInt("choice"), rs.getBoolean("correct"), q.answerIndex(), q.explanation());
                    questions.add(new Question(rs.getInt("position"), rs.getString("youtube_id"), rs.getString("title"), q.type(),
                            q.question(), q.options(), answer));
                }
            }
        }
        return new Checkpoint(row.id(), row.topicId(), row.topic(), row.kind(), row.fromLevel(), row.expiresAt(),
                List.copyOf(questions));
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static Instant instant(ResultSet rs, int column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
}
