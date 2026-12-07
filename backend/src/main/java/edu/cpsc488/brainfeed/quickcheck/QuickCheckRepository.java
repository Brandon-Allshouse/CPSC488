package edu.cpsc488.brainfeed.quickcheck;

import edu.cpsc488.brainfeed.ClientIp;
import edu.cpsc488.brainfeed.db.Database;
import edu.cpsc488.brainfeed.reading.Source;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Reads and writes the shared Quick check questions ({@code quick_check_sets}, {@code quick_checks}
 * and {@code quick_check_answers} in R__schema.sql): one set of 2-3 questions per Quick read,
 * written in the background by {@link QuickCheckWriter} and shown one at a time in the feed.
 *
 * <p>Only readings the feed would show count, by the same rule as ReadingRepository and the
 * flashcards: something was found, neither the reading nor its topic is hidden, and the topic is
 * listed. A set only counts while its title matches its reading's and it was written by the
 * current prompt; otherwise it's not shown and gets written again.
 */
public class QuickCheckRepository {

    // admin_actions.target is at most 100 characters
    static final int MAX_TARGET = 100;
    // A signed-in user doesn't see a question again in the feed for this long after answering it.
    static final Duration ANSWERED_RECENTLY = Duration.ofDays(30);
    // The same visibility rule as ReadingRepository.SHOWN (r is the reading, t its topic).
    private static final String SHOWN = "r.title IS NOT NULL AND NOT r.hidden AND NOT t.reading_hidden AND t.listed";
    // A set is current while it matches its reading and the prompt (s is the set, r its reading).
    // %d is the current prompt version.
    private static final String CURRENT = "s.title = r.title AND s.prompt_version >= %d";
    // The topics a feed is built from, plus their sub-topics and theirs, like /api/flashcards.
    // Three copies of the id array go in as parameters.
    private static final String IN_TOPICS = """
            t.id IN (SELECT t2.id FROM topics t2 LEFT JOIN topics p ON p.id = t2.parent_id
                     WHERE t2.id = ANY (?) OR t2.parent_id = ANY (?) OR p.parent_id = ANY (?))""";

    /** A Quick read that needs questions: what the prompt reads, plus its title to save with the set. */
    record ReadingToWrite(long readingId, String title, String topic, String text, String sourceName) {
    }

    /**
     * One question for the feed, without its answer or explanation, with where it came from so the
     * page can credit the source like a Quick read. Every text field is untrusted (LLM or the
     * source site): plain text only.
     */
    public record FeedCheck(long id, String question, List<String> options, int topicId, String topicName,
                            String source, String sourceName, String license, String licenseUrl, String title,
                            String url) {
    }

    /** A shown question with its answer, for checking an answer on the server. Never sent before answering. */
    record Answerable(long id, int answerIndex, String explanation) {
    }

    /** One saved question as admins see it, answer included, so they can judge it. */
    public record AdminCheck(long id, String question, List<String> options, int answerIndex, String explanation) {
    }

    /** A saved set as admins see it. */
    public record AdminSet(long id, long readingId, String title, String topic, String sourceName, String model,
                           OffsetDateTime createdAt, int answeredBy, List<AdminCheck> questions) {
    }

    private final DataSource dataSource;
    // QuickCheckPrompt.VERSION; tests pass a newer one to see older sets go stale.
    private final int version;
    private final String current;

    /** Wired up in App. */
    public QuickCheckRepository(DataSource dataSource) {
        this(dataSource, QuickCheckPrompt.VERSION);
    }

    /** For tests: as if the prompt were at this version. */
    QuickCheckRepository(DataSource dataSource, int version) {
        this.dataSource = dataSource;
        this.version = version;
        this.current = CURRENT.formatted(version);
    }

    /**
     * Shown readings with no set, or a stale one, for the writer: readings of topics someone
     * picked first, then the rest, oldest reading first. A reading of a source the code doesn't
     * know is skipped.
     */
    List<ReadingToWrite> due(int limit) {
        String sql = """
                SELECT r.id, r.title, t.name, r.extract, r.source
                FROM topic_readings r
                JOIN topics t ON t.id = r.topic_id
                LEFT JOIN topics p ON p.id = t.parent_id
                LEFT JOIN quick_check_sets s ON s.reading_id = r.id
                WHERE %s AND (s.id IS NULL OR NOT (%s))
                ORDER BY EXISTS (SELECT 1 FROM user_interests ui
                                 WHERE ui.topic_id IN (t.id, t.parent_id, p.parent_id)) DESC, r.id
                LIMIT ?
                """.formatted(SHOWN, current);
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
     * Saves a reading's questions in one transaction, replacing a stale set (and everyone's answers
     * to it: they were about the old text). Saves nothing (and returns false) if the reading is
     * gone or no longer has {@code title} (it was refreshed while the model was writing), or
     * already has a current set.
     */
    boolean save(long readingId, String title, List<QuickCheckParser.Question> questions, String model) {
        return Database.inTransaction(dataSource, conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "DELETE FROM quick_check_sets WHERE reading_id = ? AND (title <> ? OR prompt_version < ?)")) {
                ps.setLong(1, readingId);
                ps.setString(2, title);
                ps.setInt(3, version);
                ps.executeUpdate();
            }
            long setId;
            try (PreparedStatement ps = conn.prepareStatement("""
                    INSERT INTO quick_check_sets (reading_id, title, model, prompt_version)
                    SELECT id, ?, ?, ? FROM topic_readings WHERE id = ? AND title = ?
                    ON CONFLICT (reading_id) DO NOTHING RETURNING id
                    """)) {
                ps.setString(1, title);
                ps.setString(2, model);
                ps.setInt(3, version);
                ps.setLong(4, readingId);
                ps.setString(5, title);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        return false;
                    }
                    setId = rs.getLong(1);
                }
            }
            try (PreparedStatement ps = conn.prepareStatement("""
                    INSERT INTO quick_checks (set_id, position, question, option_0, option_1, option_2, option_3,
                                              answer_index, explanation)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """)) {
                for (int i = 0; i < questions.size(); i++) {
                    QuickCheckParser.Question question = questions.get(i);
                    ps.setLong(1, setId);
                    ps.setInt(2, i);
                    ps.setString(3, question.question());
                    for (int option = 0; option < QuickCheckParser.OPTIONS; option++) {
                        ps.setString(4 + option, question.options().get(option));
                    }
                    ps.setInt(8, question.answerIndex());
                    ps.setString(9, question.explanation());
                    ps.addBatch();
                }
                ps.executeBatch();
            }
            return true;
        });
    }

    /** How many sets were written in the last 24 hours, for the daily limit. */
    int writtenInLastDay() {
        String sql = "SELECT count(*) FROM quick_check_sets WHERE created_at > now() - interval '1 day'";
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
     * Questions for the feed from these topics and everything under them, only from current sets
     * of shown readings, at most one per reading so the cards aren't all about one page. Shuffled
     * in an order fixed by {@code seed}. For a signed-in user ({@code userId} not null), questions
     * they answered in the last {@link #ANSWERED_RECENTLY} are left out. Never includes answers.
     */
    public List<FeedCheck> forTopics(Collection<Integer> topicIds, Long userId, long seed, int limit) {
        String sql = """
                SELECT * FROM (
                    SELECT q.id, q.question, q.option_0, q.option_1, q.option_2, q.option_3,
                           t.id AS topic_id, t.name AS topic_name, r.source, r.page_id, r.item_key, r.title,
                           r.item_license, hashtextextended(q.id::text, ?) AS shuffle,
                           row_number() OVER (PARTITION BY s.id ORDER BY hashtextextended(q.id::text, ?) DESC) AS pick
                    FROM quick_checks q
                    JOIN quick_check_sets s ON s.id = q.set_id
                    JOIN topic_readings r ON r.id = s.reading_id
                    JOIN topics t ON t.id = r.topic_id
                    WHERE %s AND %s AND %s
                      AND NOT EXISTS (SELECT 1 FROM quick_check_answers a
                                      WHERE a.user_id = ? AND a.check_id = q.id AND a.last_answered_at > now() - ?::interval)
                ) picked
                WHERE pick = 1
                ORDER BY shuffle DESC, id
                LIMIT ?
                """.formatted(current, SHOWN, IN_TOPICS);
        List<FeedCheck> checks = new ArrayList<>();
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            var ids = conn.createArrayOf("integer", topicIds.toArray());
            ps.setLong(1, seed);
            ps.setLong(2, seed);
            ps.setArray(3, ids);
            ps.setArray(4, ids);
            ps.setArray(5, ids);
            // a guest has no answers; -1 is never a user id
            ps.setLong(6, userId == null ? -1 : userId);
            ps.setString(7, ANSWERED_RECENTLY.toDays() + " days");
            ps.setInt(8, limit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    feedCheck(rs).ifPresent(checks::add);
                }
            }
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
        return checks;
    }

    // A row as a feed question, or empty if its source or link isn't one the code can vouch for
    // (the same rule ReadingRepository uses before showing a reading).
    private static Optional<FeedCheck> feedCheck(ResultSet rs) throws SQLException {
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
        return Optional.of(new FeedCheck(rs.getLong("id"), rs.getString("question"), options(rs),
                rs.getInt("topic_id"), rs.getString("topic_name"), source.id(), source.displayName(),
                license.get().label(), license.get().url(), rs.getString("title"), url));
    }

    private static List<String> options(ResultSet rs) throws SQLException {
        return List.of(rs.getString("option_0"), rs.getString("option_1"), rs.getString("option_2"),
                rs.getString("option_3"));
    }

    /**
     * A question with its answer, if it's one the feed could show right now (current set, shown
     * reading, listed topic). Anything else, including a made-up id, is empty, so a hidden or
     * replaced question can't be used to read answers.
     */
    Optional<Answerable> findShown(long checkId) {
        String sql = """
                SELECT q.id, q.answer_index, q.explanation
                FROM quick_checks q
                JOIN quick_check_sets s ON s.id = q.set_id
                JOIN topic_readings r ON r.id = s.reading_id
                JOIN topics t ON t.id = r.topic_id
                WHERE q.id = ? AND %s AND %s
                """.formatted(current, SHOWN);
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, checkId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next()
                        ? Optional.of(new Answerable(rs.getLong("id"), rs.getInt("answer_index"), rs.getString("explanation")))
                        : Optional.empty();
            }
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * Remembers a signed-in user's answer. Only the first answer is kept (choice, correct and
     * answered_at never change), so a right first answer counts toward the daily goal once ever;
     * answering again only moves last_answered_at. Returns true if this was the first answer.
     * Nothing is saved if the question was deleted meanwhile.
     */
    boolean recordAnswer(long userId, long checkId, int choice, boolean correct) {
        // xmax = 0 only on a freshly inserted row, so it tells a first answer from an update
        String sql = """
                INSERT INTO quick_check_answers (user_id, check_id, choice, correct)
                SELECT ?, id, ?, ? FROM quick_checks WHERE id = ?
                ON CONFLICT (user_id, check_id) DO UPDATE SET last_answered_at = GREATEST(now(), quick_check_answers.answered_at)
                RETURNING (xmax = 0) AS first
                """;
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            ps.setInt(2, choice);
            ps.setBoolean(3, correct);
            ps.setLong(4, checkId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getBoolean("first");
            }
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * The newest sets whose title matches the ILIKE pattern, with their questions (answers
     * included) and how many people answered any of them, for the admin page.
     */
    public List<AdminSet> adminList(String titlePattern, int limit) {
        String sql = """
                SELECT s.id, s.reading_id, s.title, t.name AS topic, r.source, s.model, s.created_at,
                       (SELECT count(DISTINCT a.user_id) FROM quick_check_answers a
                        JOIN quick_checks c ON c.id = a.check_id WHERE c.set_id = s.id) AS answered_by,
                       q.id AS check_id, q.question, q.option_0, q.option_1, q.option_2, q.option_3,
                       q.answer_index, q.explanation
                FROM (SELECT * FROM quick_check_sets WHERE title ILIKE ? ORDER BY created_at DESC, id DESC LIMIT ?) s
                JOIN topic_readings r ON r.id = s.reading_id
                JOIN topics t ON t.id = r.topic_id
                JOIN quick_checks q ON q.set_id = s.id
                ORDER BY s.created_at DESC, s.id DESC, q.position
                """;
        Map<Long, AdminSet> sets = new LinkedHashMap<>();
        Map<Long, List<AdminCheck>> questions = new LinkedHashMap<>();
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
                                rs.getObject("created_at", OffsetDateTime.class), rs.getInt("answered_by"), List.of()));
                        questions.put(id, new ArrayList<>());
                    }
                    questions.get(id).add(new AdminCheck(rs.getLong("check_id"), rs.getString("question"), options(rs),
                            rs.getInt("answer_index"), rs.getString("explanation")));
                }
            }
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
        return sets.values().stream()
                .map(set -> new AdminSet(set.id(), set.readingId(), set.title(), set.topic(), set.sourceName(),
                        set.model(), set.createdAt(), set.answeredBy(), List.copyOf(questions.get(set.id()))))
                .toList();
    }

    /**
     * An admin's "rewrite": deletes the set, so the background writer makes a new one, and logs it
     * in admin_actions in the same transaction. Everyone's answers to it go too (they were about
     * the bad text). Returns false if there was no such set.
     */
    public boolean rewrite(long adminId, String adminIp, long setId, String reason) {
        return Database.inTransaction(dataSource, conn -> {
            String title;
            try (PreparedStatement ps = conn.prepareStatement("DELETE FROM quick_check_sets WHERE id = ? RETURNING title")) {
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
                    VALUES (?, CAST(? AS inet), 'rewrite_quick_checks', ?, ?)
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
