package edu.cpsc488.brainfeed.admin;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import edu.cpsc488.brainfeed.ClientIp;
import edu.cpsc488.brainfeed.db.Database;
import edu.cpsc488.brainfeed.reading.ReadingRepository;
import edu.cpsc488.brainfeed.reading.Source;
import edu.cpsc488.brainfeed.reading.WikiImage;
import edu.cpsc488.brainfeed.study.StudyMaterial;
import edu.cpsc488.brainfeed.topics.TopicReviewer;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * Database side of the admin page: user and video bans, AI topic removals, quiz reports, Quick
 * reads, the counts on the overview, and the admin_actions log. Each change is written in one
 * transaction together with its log entry, so there's never a ban without a record of who did it.
 *
 * <p>Only AdminController should use this. It doesn't check who is asking.
 */
public class AdminRepository {

    /**
     * A user as admins see them. Unlike {@code User}, includes whether and why they're banned, and
     * the IP addresses they signed up and last logged in from (null for accounts from before IPs
     * were recorded).
     */
    public record AdminUser(long id, String username, String email, OffsetDateTime createdAt, boolean admin,
                            OffsetDateTime bannedAt, String banReason, String signupIp, String lastLoginIp,
                            OffsetDateTime lastLoginAt) {
    }

    /** A video in the feed, as the admin video search shows it. */
    public record AdminVideo(String youtubeId, String title, String channelTitle, String topic) {
    }

    /** bannedBy is the admin's username, or null if that account was deleted. */
    public record BannedVideo(String youtubeId, String title, String reason, String bannedBy, OffsetDateTime bannedAt) {
    }

    /** ip is where the admin did it from. */
    public record AdminAction(long id, String admin, String action, String target, String reason, String ip,
                              OffsetDateTime createdAt) {
    }

    // host() turns an INET into plain text like "192.0.2.1", without the "/32" Postgres would add.
    private static final String USER_COLUMNS = """
            id, username, email, created_at, is_admin, banned_at, ban_reason,
            host(signup_ip) AS signup_ip, host(last_login_ip) AS last_login_ip, last_login_at""";

    /** The counts on the admin overview. */
    public record Stats(long users, long bannedUsers, long admins, long videos, long bannedVideos) {
    }

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final TypeReference<List<String>> STRINGS = new TypeReference<>() {
    };
    private static final TypeReference<List<StudyMaterial.Question>> QUESTIONS = new TypeReference<>() {
    };

    private final DataSource dataSource;

    /** Wired up in App. */
    public AdminRepository(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    /** User and video counts for the admin overview, in one query. */
    public Stats stats() {
        String sql = """
                SELECT (SELECT count(*) FROM users) AS users,
                       (SELECT count(*) FROM users WHERE banned_at IS NOT NULL) AS banned_users,
                       (SELECT count(*) FROM users WHERE is_admin) AS admins,
                       (SELECT count(*) FROM videos) AS videos,
                       (SELECT count(*) FROM banned_videos) AS banned_videos
                """;
        return query(sql, ps -> { }, rs -> new Stats(rs.getLong("users"), rs.getLong("banned_users"),
                rs.getLong("admins"), rs.getLong("videos"), rs.getLong("banned_videos"))).getFirst();
    }

    /**
     * The ?status= filter on the admin user search. Each value carries its own fixed piece of SQL,
     * so nothing an admin types ever becomes part of the query text.
     */
    public enum UserStatus {
        /** Everyone. */
        ALL("true"),
        /** Regular accounts that can use the site: not banned and not admins. */
        ACTIVE("banned_at IS NULL AND NOT is_admin"),
        /** Banned accounts. */
        BANNED("banned_at IS NOT NULL"),
        /** Admins. */
        ADMIN("is_admin");

        private final String sql;

        UserStatus(String sql) {
            this.sql = sql;
        }
    }

    /** Every user matching {@code pattern}; see {@link #searchUsers(String, UserStatus, int)}. */
    public List<AdminUser> searchUsers(String pattern, int limit) {
        return searchUsers(pattern, UserStatus.ALL, limit);
    }

    /**
     * Newest users first, matching the username, the email, or either IP address, so admins can
     * find other accounts from the same place, and narrowed to one {@code status}. The filter runs
     * here rather than on the page, so it isn't only applied to the first {@code limit} rows.
     * {@code pattern} is a ready-made ILIKE pattern (see AdminController.likePattern).
     */
    public List<AdminUser> searchUsers(String pattern, UserStatus status, int limit) {
        String sql = "SELECT " + USER_COLUMNS + """

                FROM users
                WHERE (username ILIKE ? ESCAPE '\\' OR email ILIKE ? ESCAPE '\\'
                   OR host(signup_ip) ILIKE ? ESCAPE '\\' OR host(last_login_ip) ILIKE ? ESCAPE '\\')
                  AND (%s)
                ORDER BY created_at DESC, id DESC
                LIMIT ?
                """.formatted(status.sql);
        return query(sql, ps -> {
            for (int i = 1; i <= 4; i++) {
                ps.setString(i, pattern);
            }
            ps.setInt(5, limit);
        }, AdminRepository::mapUser);
    }

    /** One user, banned or not, or empty if there's no such id. */
    public Optional<AdminUser> findUser(long id) {
        String sql = "SELECT " + USER_COLUMNS + " FROM users WHERE id = ?";
        return query(sql, ps -> ps.setLong(1, id), AdminRepository::mapUser).stream().findFirst();
    }

    /**
     * Bans a user and logs them out everywhere by deleting their sessions. Returns false if the
     * user doesn't exist or is an admin (the database refuses to ban admins too).
     */
    public boolean banUser(long adminId, String adminIp, long userId, String reason) {
        return inTransaction(conn -> {
            int changed = update(conn, """
                    UPDATE users SET banned_at = now(), ban_reason = ?
                    WHERE id = ? AND NOT is_admin
                    """, ps -> {
                ps.setString(1, reason);
                ps.setLong(2, userId);
            });
            if (changed == 0) {
                return false;
            }
            update(conn, "DELETE FROM sessions WHERE user_id = ?", ps -> ps.setLong(1, userId));
            logUserAction(conn, adminId, adminIp, "ban_user", userId, reason);
            return true;
        });
    }

    /** Returns false if the user doesn't exist or wasn't banned. */
    public boolean unbanUser(long adminId, String adminIp, long userId) {
        return inTransaction(conn -> {
            int changed = update(conn, """
                    UPDATE users SET banned_at = NULL, ban_reason = NULL
                    WHERE id = ? AND banned_at IS NOT NULL
                    """, ps -> ps.setLong(1, userId));
            if (changed == 0) {
                return false;
            }
            logUserAction(conn, adminId, adminIp, "unban_user", userId, null);
            return true;
        });
    }

    /** Videos in the feed whose title, channel or id matches, from any topic. */
    public List<AdminVideo> searchVideos(String pattern, int limit) {
        return searchVideos(pattern, null, limit);
    }

    /**
     * Videos in the feed whose title, channel or id matches, newest first. With a {@code topicId},
     * only that topic's videos and, when it's a subject, its sub-topics' too, so picking "Math"
     * also finds the Algebra videos. Null means every topic.
     */
    public List<AdminVideo> searchVideos(String pattern, Integer topicId, int limit) {
        String sql = """
                SELECT v.youtube_id, v.title, v.channel_title, t.name AS topic
                FROM videos v JOIN topics t ON t.id = v.topic_id
                WHERE (v.title ILIKE ? ESCAPE '\\' OR v.channel_title ILIKE ? ESCAPE '\\' OR v.youtube_id ILIKE ? ESCAPE '\\')
                  AND (CAST(? AS integer) IS NULL OR t.id = ? OR t.parent_id = ?)
                ORDER BY v.fetched_at DESC, v.youtube_id
                LIMIT ?
                """;
        return query(sql, ps -> {
            ps.setString(1, pattern);
            ps.setString(2, pattern);
            ps.setString(3, pattern);
            for (int i = 4; i <= 6; i++) {
                ps.setObject(i, topicId, Types.INTEGER);
            }
            ps.setInt(7, limit);
        }, rs -> new AdminVideo(rs.getString("youtube_id"), rs.getString("title"),
                rs.getString("channel_title"), rs.getString("topic")));
    }

    /** The video blacklist, newest ban first. */
    public List<BannedVideo> bannedVideos(int limit) {
        String sql = """
                SELECT b.youtube_id, b.title, b.reason, u.username AS banned_by, b.banned_at
                FROM banned_videos b LEFT JOIN users u ON u.id = b.banned_by
                ORDER BY b.banned_at DESC, b.youtube_id
                LIMIT ?
                """;
        return query(sql, ps -> ps.setInt(1, limit), rs -> new BannedVideo(rs.getString("youtube_id"),
                rs.getString("title"), rs.getString("reason"), rs.getString("banned_by"),
                rs.getObject("banned_at", OffsetDateTime.class)));
    }

    /**
     * Blacklists a video and removes it from the feed. Deleting the row also deletes everyone's
     * likes and dislikes of it. Works for videos we haven't fetched yet, too. Banning an
     * already-banned video just updates the reason.
     */
    public void banVideo(long adminId, String adminIp, String youtubeId, String reason) {
        inTransaction(conn -> {
            update(conn, """
                    INSERT INTO banned_videos (youtube_id, title, reason, banned_by)
                    VALUES (?, (SELECT title FROM videos WHERE youtube_id = ?), ?, ?)
                    ON CONFLICT (youtube_id) DO UPDATE SET reason = EXCLUDED.reason
                    """, ps -> {
                ps.setString(1, youtubeId);
                ps.setString(2, youtubeId);
                ps.setString(3, reason);
                ps.setLong(4, adminId);
            });
            update(conn, "DELETE FROM videos WHERE youtube_id = ?", ps -> ps.setString(1, youtubeId));
            logAction(conn, adminId, adminIp, "ban_video", youtubeId, reason);
            return true;
        });
    }

    /**
     * Takes a video off the blacklist. It isn't put back right away: it shows up again the next
     * time its topic is refreshed from YouTube. Returns false if it wasn't banned.
     */
    public boolean unbanVideo(long adminId, String adminIp, String youtubeId) {
        return inTransaction(conn -> {
            int changed = update(conn, "DELETE FROM banned_videos WHERE youtube_id = ?",
                    ps -> ps.setString(1, youtubeId));
            if (changed == 0) {
                return false;
            }
            logAction(conn, adminId, adminIp, "unban_video", youtubeId, null);
            return true;
        });
    }

    /**
     * An AI-added topic, for admins to review. addedBy is null if that account was deleted. status
     * is {@link #TOPIC_WAITING}, {@link #TOPIC_HELD} or {@link #TOPIC_LISTED}.
     */
    public record AiTopic(int id, String name, String subject, String addedBy, OffsetDateTime createdAt, long picks,
                          String status) {
    }

    /** The AI review hasn't looked at it yet; only its followers see it. */
    public static final String TOPIC_WAITING = "waiting";
    /** The review couldn't clear it; only its followers see it until an admin approves or removes it. */
    public static final String TOPIC_HELD = "held";
    /** Everyone can see it. */
    public static final String TOPIC_LISTED = "listed";

    /**
     * AI-added topics with who added them and how many people picked them. The ones only their
     * followers can see come first (held, then waiting), since those are the ones that need an
     * admin, then the rest newest first.
     */
    public List<AiTopic> aiTopics(int limit) {
        String sql = """
                SELECT t.id, t.name, p.name AS subject, u.username AS added_by, t.created_at,
                       (SELECT count(*) FROM user_interests ui WHERE ui.topic_id = t.id) AS picks,
                       CASE WHEN t.listed THEN ? WHEN t.held_for_admin THEN ? ELSE ? END AS status
                FROM topics t
                LEFT JOIN topics p ON p.id = t.parent_id
                LEFT JOIN users u ON u.id = t.created_by
                WHERE t.source = 'ai'
                ORDER BY t.listed, t.held_for_admin DESC, t.created_at DESC, t.id DESC
                LIMIT ?
                """;
        return query(sql, ps -> {
            ps.setString(1, TOPIC_LISTED);
            ps.setString(2, TOPIC_HELD);
            ps.setString(3, TOPIC_WAITING);
            ps.setInt(4, limit);
        }, rs -> new AiTopic(rs.getInt("id"), rs.getString("name"), rs.getString("subject"),
                rs.getString("added_by"), rs.getObject("created_at", OffsetDateTime.class), rs.getLong("picks"),
                rs.getString("status")));
    }

    /**
     * Lets everyone see an AI-added topic that's waiting for its review or held by it. It counts as
     * reviewed by the current version, so the review doesn't run on it afterwards and overrule the
     * admin. Returns false if there's no such topic or everyone can already see it.
     */
    public boolean approveAiTopic(long adminId, String adminIp, int topicId) {
        return inTransaction(conn -> {
            int changed = update(conn, """
                    UPDATE topics SET held_for_admin = false, reviewed_at = coalesce(reviewed_at, now()),
                                      review_version = greatest(coalesce(review_version, 1), ?)
                    WHERE id = ? AND source = 'ai' AND NOT listed
                    """, ps -> {
                ps.setInt(1, TopicReviewer.REVIEW_VERSION);
                ps.setInt(2, topicId);
            });
            if (changed == 0) {
                return false;
            }
            logTopicAction(conn, adminId, adminIp, "approve_topic", topicId, null);
            return true;
        });
    }

    /**
     * Removes an AI-added topic and blocks its name, so asking the AI again can't bring it back.
     * Removing a subject removes its topics too. Their videos go with them (and so out of
     * everyone's playlists and history), the same as banning those videos. Seeded topics can't be
     * removed this way. Returns false if there's no AI topic with that id.
     */
    public boolean removeAiTopic(long adminId, String adminIp, int topicId, String reason) {
        return inTransaction(conn -> {
            List<String> names = new ArrayList<>();
            // FOR UPDATE: if two admins remove the same topic at once, the second waits, then finds the row
            // gone and returns false, so the removal is logged only once.
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT name FROM topics WHERE id = ? AND source = 'ai' FOR UPDATE")) {
                ps.setInt(1, topicId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        return false;
                    }
                    names.add(rs.getString(1));
                }
            }
            update(conn, """
                    INSERT INTO banned_topic_names (name_lower, reason, banned_by)
                    VALUES (lower(?), ?, ?)
                    ON CONFLICT (name_lower) DO UPDATE SET reason = EXCLUDED.reason
                    """, ps -> {
                ps.setString(1, names.get(0));
                ps.setString(2, reason);
                ps.setLong(3, adminId);
            });
            update(conn, "DELETE FROM topics WHERE id = ?", ps -> ps.setInt(1, topicId));
            logAction(conn, adminId, adminIp, "remove_topic", names.get(0) + " (#" + topicId + ")", reason);
            return true;
        });
    }

    /** How many of a video's reports gave each reason (QuizReportController.REASONS). */
    public record ReasonCounts(long wrongAnswer, long confusing, long notAboutVideo, long other) {
    }

    /**
     * A reported video's summary and quiz, with the answers and explanations (admins need them to
     * judge it). Everything but the counts was written by the LLM or a user: plain text only.
     *
     * @param details the newest few things reporters typed, newest first
     */
    public record QuizReport(String youtubeId, String title, long reports, OffsetDateTime lastReportedAt,
                             ReasonCounts reasons, List<String> details, String summary,
                             List<StudyMaterial.Question> questions, String source, OffsetDateTime writtenAt) {
    }

    /** How many reporters' own words the admin list shows per video. */
    static final int DETAILS_SHOWN = 5;

    /** Reported quizzes, most reported first, then the most recently reported. */
    public List<QuizReport> quizReports(int limit) {
        String sql = """
                WITH counted AS (
                    SELECT youtube_id, count(*) AS reports, max(reported_at) AS last_reported_at,
                           count(*) FILTER (WHERE reason = 'wrong_answer') AS wrong_answer,
                           count(*) FILTER (WHERE reason = 'confusing') AS confusing,
                           count(*) FILTER (WHERE reason = 'not_about_video') AS not_about_video,
                           count(*) FILTER (WHERE reason = 'other') AS other
                    FROM quiz_reports
                    GROUP BY youtube_id
                    ORDER BY reports DESC, last_reported_at DESC, youtube_id
                    LIMIT ?
                )
                SELECT c.*, v.title, s.summary, s.questions, s.source, s.created_at,
                       (SELECT coalesce(json_agg(d.details), '[]') FROM (
                            SELECT details FROM quiz_reports
                            WHERE youtube_id = c.youtube_id AND details IS NOT NULL
                            ORDER BY reported_at DESC LIMIT ?) d) AS details
                FROM counted c
                JOIN video_study s ON s.youtube_id = c.youtube_id
                JOIN videos v ON v.youtube_id = c.youtube_id
                ORDER BY c.reports DESC, c.last_reported_at DESC, c.youtube_id
                """;
        return query(sql, ps -> {
            ps.setInt(1, limit);
            ps.setInt(2, DETAILS_SHOWN);
        }, rs -> new QuizReport(rs.getString("youtube_id"), rs.getString("title"), rs.getLong("reports"),
                rs.getObject("last_reported_at", OffsetDateTime.class),
                new ReasonCounts(rs.getLong("wrong_answer"), rs.getLong("confusing"),
                        rs.getLong("not_about_video"), rs.getLong("other")),
                json(rs.getString("details"), STRINGS), rs.getString("summary"),
                json(rs.getString("questions"), QUESTIONS), rs.getString("source"),
                rs.getObject("created_at", OffsetDateTime.class)));
    }

    /**
     * Deletes a video's summary and quiz so the next person who opens it gets a new one. Its reports
     * and everyone's "Review what you missed" clears go with it (foreign keys ON DELETE CASCADE).
     * Answers to it stay with their points, but their youtube_id becomes NULL (ON DELETE SET NULL):
     * scores never go down, the old answers leave "Review what you missed", and the new quiz can
     * be answered (and scored) again. Returns false if the video has no quiz.
     */
    public boolean rewriteQuiz(long adminId, String adminIp, String youtubeId, String reason) {
        return inTransaction(conn -> {
            int deleted = update(conn, "DELETE FROM video_study WHERE youtube_id = ?", ps -> ps.setString(1, youtubeId));
            if (deleted == 0) {
                return false;
            }
            logAction(conn, adminId, adminIp, "rewrite_quiz", youtubeId, reason);
            return true;
        });
    }

    /** Clears a video's reports, keeping its quiz. Returns false if it had none. */
    public boolean dismissQuizReports(long adminId, String adminIp, String youtubeId, String reason) {
        return inTransaction(conn -> {
            int deleted = update(conn, "DELETE FROM quiz_reports WHERE youtube_id = ?", ps -> ps.setString(1, youtubeId));
            if (deleted == 0) {
                return false;
            }
            logAction(conn, adminId, adminIp, "dismiss_quiz_reports", youtubeId, reason);
            return true;
        });
    }

    /**
     * One topic's Quick read from one source, as admins see it. title, extract and url are null
     * when nothing fits; fetchedAt is null when that source hasn't looked the topic up yet.
     * hidden is true when readers can't see it, because this reading was hidden or because the
     * whole topic's Quick reads were (topicHidden). readingId is the row's id, null with no row.
     * image is the reading's Commons picture with its credit (null when it has none), so admins
     * see what "Hide picture" would hide. The text is from the source: plain text only.
     */
    public record AdminReading(int topicId, String topic, String subject, String source, String sourceName,
                               Long readingId, String title, String extract, String url, OffsetDateTime fetchedAt,
                               boolean hidden, boolean topicHidden, boolean refreshRequested, WikiImage image) {
    }

    /**
     * The ?status= filter on the admin Quick reads list. Like {@link UserStatus}, each value is a
     * fixed piece of SQL ({@code t} is the topic, {@code r} its stored reading from one source, if any).
     */
    public enum ReadingStatus {
        /** Stored readings, found or not, plus every source of a topic hidden as a whole. */
        ALL("r.topic_id IS NOT NULL OR t.reading_hidden"),
        /** What readers see: not hidden, with something found. */
        SHOWN("NOT t.reading_hidden AND NOT coalesce(r.hidden, false) AND r.title IS NOT NULL"),
        /** Hidden by an admin: this reading, or the whole topic. */
        HIDDEN("t.reading_hidden OR coalesce(r.hidden, false)"),
        /** Waiting for the lookup an admin asked for. */
        REFRESH("r.refresh_requested"),
        /**
         * Not hidden but nothing to show: never looked up yet, or looked up with nothing found.
         * Includes topics a source has no stored row for at all, which ALL leaves out.
         */
        MISSING("NOT t.reading_hidden AND NOT coalesce(r.hidden, false) AND r.title IS NULL");

        private final String sql;

        ReadingStatus(String sql) {
            this.sql = sql;
        }
    }

    // Every source as a row (source id, its place in the list), so each topic is listed once per
    // source. Built from the Source enum, never from a request.
    private static final String SOURCE_ROWS = Arrays.stream(Source.values())
            .map(source -> "('" + source.id() + "', " + source.ordinal() + ")")
            .collect(Collectors.joining(", ", "(VALUES ", ")"));

    /** Readings matching a name pattern; see {@link #readings(String, ReadingStatus, Source, int)}. */
    public List<AdminReading> readings(String pattern, int limit) {
        return readings(pattern, ReadingStatus.ALL, null, limit);
    }

    /** Readings from every source; see {@link #readings(String, ReadingStatus, Source, int)}. */
    public List<AdminReading> readings(String pattern, ReadingStatus status, int limit) {
        return readings(pattern, status, null, limit);
    }

    /**
     * Readings of topics matching a name pattern, one row per topic and source, narrowed to one
     * {@code status} and, unless it's null, one {@code source}: hidden ones first, then by topic
     * name and source. {@code pattern} is a ready-made ILIKE pattern (see AdminController.likePattern).
     */
    public List<AdminReading> readings(String pattern, ReadingStatus status, Source source, int limit) {
        String sql = """
                SELECT t.id, t.name, p.name AS subject, s.source, r.id AS reading_id, r.page_id, r.item_key,
                       r.title, r.extract, r.fetched_at, t.reading_hidden, coalesce(r.hidden, false) AS row_hidden,
                       coalesce(r.refresh_requested, false) AS refresh_requested, r.image_url, r.image_width,
                       r.image_height, r.image_license, r.image_artist, r.image_file, %s
                FROM topics t
                CROSS JOIN %s AS s (source, place)
                LEFT JOIN topics p ON p.id = t.parent_id
                LEFT JOIN topic_readings r ON r.topic_id = t.id AND r.source = s.source
                WHERE (%s) AND t.name ILIKE ? ESCAPE '\\'
                  AND (CAST(? AS text) IS NULL OR s.source = ?)
                ORDER BY t.reading_hidden OR coalesce(r.hidden, false) DESC, lower(t.name), t.id, s.place
                LIMIT ?
                """.formatted(ReadingRepository.IMAGE_BLOCKED, SOURCE_ROWS, status.sql);
        String sourceId = source == null ? null : source.id();
        return query(sql, ps -> {
            ps.setString(1, pattern);
            ps.setString(2, sourceId);
            ps.setString(3, sourceId);
            ps.setInt(4, limit);
        }, rs -> {
            // the source column only ever holds ids from the Source enum (SOURCE_ROWS)
            Source rowSource = Source.fromId(rs.getString("source")).orElseThrow();
            long pageId = rs.getLong("page_id");
            Long page = rs.wasNull() ? null : pageId;
            String url = rs.getString("title") == null ? null : rowSource.link(page, rs.getString("item_key"));
            long readingId = rs.getLong("reading_id");
            Long id = rs.wasNull() ? null : readingId;
            boolean topicHidden = rs.getBoolean("reading_hidden");
            return new AdminReading(rs.getInt("id"), rs.getString("name"), rs.getString("subject"), rowSource.id(),
                    rowSource.displayName(), id, rs.getString("title"), rs.getString("extract"), url,
                    rs.getObject("fetched_at", OffsetDateTime.class), topicHidden || rs.getBoolean("row_hidden"),
                    topicHidden, rs.getBoolean("refresh_requested"), ReadingRepository.image(rs));
        });
    }

    /** {@link #refreshReading(long, String, int, Source)} for every source of the topic. */
    public boolean refreshReading(long adminId, String adminIp, int topicId) {
        return refreshReading(adminId, adminIp, topicId, null);
    }

    /**
     * Marks a topic's reading from {@code source} (from every source when null) to be looked up
     * again. ReadingRefresher does it on its next run (within 10 minutes); nothing is fetched
     * here. Returns false if there's no stored reading yet (it's already waiting for its first
     * lookup then).
     */
    public boolean refreshReading(long adminId, String adminIp, int topicId, Source source) {
        return inTransaction(conn -> {
            int changed = update(conn, """
                    UPDATE topic_readings SET refresh_requested = true
                    WHERE topic_id = ? AND (CAST(? AS text) IS NULL OR source = ?)
                    """, ps -> {
                ps.setInt(1, topicId);
                ps.setString(2, source == null ? null : source.id());
                ps.setString(3, source == null ? null : source.id());
            });
            if (changed == 0) {
                return false;
            }
            logTopicAction(conn, adminId, adminIp, "refresh_reading", topicId, source, null);
            return true;
        });
    }

    /** {@link #hideReading(long, String, int, Source, String)} for the whole topic. */
    public boolean hideReading(long adminId, String adminIp, int topicId, String reason) {
        return hideReading(adminId, adminIp, topicId, null, reason);
    }

    /**
     * Stops showing a topic's Quick read from {@code source} until it's unhidden, or, when
     * {@code source} is null, every source's (a flag on the topic, which also covers sources not
     * looked up yet). Refreshes don't undo either. Hiding a hidden one just logs the new reason.
     * Returns false if there's no such topic, or no stored reading from that source.
     */
    public boolean hideReading(long adminId, String adminIp, int topicId, Source source, String reason) {
        return inTransaction(conn -> {
            int changed = source == null
                    ? update(conn, "UPDATE topics SET reading_hidden = true WHERE id = ?", ps -> ps.setInt(1, topicId))
                    : update(conn, "UPDATE topic_readings SET hidden = true WHERE topic_id = ? AND source = ?", ps -> {
                        ps.setInt(1, topicId);
                        ps.setString(2, source.id());
                    });
            if (changed == 0) {
                return false;
            }
            logTopicAction(conn, adminId, adminIp, "hide_reading", topicId, source, reason);
            return true;
        });
    }

    /** {@link #unhideReading(long, String, int, Source)} for the whole topic. */
    public boolean unhideReading(long adminId, String adminIp, int topicId) {
        return unhideReading(adminId, adminIp, topicId, null);
    }

    /**
     * Shows a hidden Quick read again: the one from {@code source}, or with null, the whole topic's
     * (a reading hidden on its own stays hidden). Returns false if it wasn't hidden that way.
     */
    public boolean unhideReading(long adminId, String adminIp, int topicId, Source source) {
        return inTransaction(conn -> {
            int changed = source == null
                    ? update(conn, "UPDATE topics SET reading_hidden = false WHERE id = ? AND reading_hidden",
                            ps -> ps.setInt(1, topicId))
                    : update(conn, "UPDATE topic_readings SET hidden = false WHERE topic_id = ? AND source = ? AND hidden",
                            ps -> {
                                ps.setInt(1, topicId);
                                ps.setString(2, source.id());
                            });
            if (changed == 0) {
                return false;
            }
            logTopicAction(conn, adminId, adminIp, "unhide_reading", topicId, source, null);
            return true;
        });
    }

    /**
     * A Commons file an admin hid from Quick reads. hiddenFrom is the reading it was hidden on
     * ("Photosynthesis - Wikipedia"), blockedBy the admin's username (null once that account is
     * deleted). The file name came from Commons: plain text only.
     */
    public record BlockedPicture(long id, String file, String filePage, String hiddenFrom, String reason,
                                 String blockedBy, OffsetDateTime blockedAt) {
    }

    /**
     * Hides the Commons picture on a topic's reading from {@code source}: blocks its file name
     * (blocked_commons_files) and takes the picture off every reading that has that file, so it's
     * gone everywhere at once and a refresh can't bring it back (ReadingRepository.save). The
     * reading itself stays. Hiding a file that's already blocked just updates the reason. Returns
     * false when that reading has no picture.
     */
    public boolean hidePicture(long adminId, String adminIp, int topicId, Source source, String reason) {
        return inTransaction(conn -> {
            // FOR UPDATE: a refresh saving this row at the same moment waits for the block, and
            // then leaves the picture off
            List<String> files = query(conn, """
                    SELECT image_file FROM topic_readings
                    WHERE topic_id = ? AND source = ? AND image_file IS NOT NULL
                    FOR UPDATE
                    """, ps -> {
                ps.setInt(1, topicId);
                ps.setString(2, source.id());
            }, rs -> rs.getString(1));
            if (files.isEmpty()) {
                return false;
            }
            String file = files.getFirst();
            update(conn, """
                    INSERT INTO blocked_commons_files (file_name, hidden_from, reason, blocked_by)
                    SELECT ?, left(name || ' - ' || ?, 120), ?, ? FROM topics WHERE id = ?
                    ON CONFLICT (file_name) DO UPDATE SET reason = EXCLUDED.reason
                    """, ps -> {
                ps.setString(1, file);
                ps.setString(2, source.displayName());
                ps.setString(3, reason);
                ps.setLong(4, adminId);
                ps.setInt(5, topicId);
            });
            update(conn, """
                    UPDATE topic_readings SET image_url = NULL, image_width = NULL, image_height = NULL,
                        image_license = NULL, image_artist = NULL, image_file = NULL
                    WHERE image_file = ?
                    """, ps -> ps.setString(1, file));
            logAction(conn, adminId, adminIp, "hide_picture", pictureTarget(file), reason);
            return true;
        });
    }

    /**
     * Lets a hidden Commons file be shown again. Nothing is put back right away: a reading gets the
     * picture again the next time it's looked up (Refresh does that within about 10 minutes).
     * Returns false if there's no such block.
     */
    public boolean allowPicture(long adminId, String adminIp, long blockId) {
        return inTransaction(conn -> {
            List<String> files = query(conn, "DELETE FROM blocked_commons_files WHERE id = ? RETURNING file_name",
                    ps -> ps.setLong(1, blockId), rs -> rs.getString(1));
            if (files.isEmpty()) {
                return false;
            }
            logAction(conn, adminId, adminIp, "allow_picture", pictureTarget(files.getFirst()), null);
            return true;
        });
    }

    // admin_actions.target holds at most 100 characters, and Commons names can be longer
    static String pictureTarget(String file) {
        String target = "File:" + file;
        return target.length() <= 100 ? target : target.substring(0, 99) + "…";
    }

    /** The hidden Commons files, newest first. */
    public List<BlockedPicture> blockedPictures(int limit) {
        return query("""
                SELECT b.id, b.file_name, b.hidden_from, b.reason, u.username, b.blocked_at
                FROM blocked_commons_files b LEFT JOIN users u ON u.id = b.blocked_by
                ORDER BY b.blocked_at DESC, b.id DESC
                LIMIT ?
                """, ps -> ps.setInt(1, limit), rs -> new BlockedPicture(rs.getLong("id"), rs.getString("file_name"),
                WikiImage.filePage(rs.getString("file_name")), rs.getString("hidden_from"), rs.getString("reason"),
                rs.getString("username"), rs.getObject("blocked_at", OffsetDateTime.class)));
    }

    /** Shown as the admin for removals made by the background AI review (topics/TopicReviewer). */
    public static final String AI_REVIEW = "AI review";

    // The AI review logs its removals with no admin and no IP. Deleting an admin's account clears
    // both on their rows too, so UserRepository.delete also marks them admin_deleted; without that
    // their removals would be credited to the AI.
    private static final String ADMIN_LABEL = "CASE WHEN a.admin_id IS NULL AND a.ip IS NULL AND NOT a.admin_deleted"
            + " AND a.action = 'remove_topic' THEN '" + AI_REVIEW + "' ELSE u.username END";

    /**
     * Every kind of admin action, as stored in admin_actions.action. The ?action= filter on the
     * admin log only takes one of these.
     */
    public static final List<String> ACTIONS = List.of("ban_user", "unban_user", "ban_video", "unban_video",
            "remove_topic", "approve_topic", "rewrite_quiz", "dismiss_quiz_reports", "refresh_reading",
            "hide_reading", "unhide_reading", "rewrite_flashcards", "hide_picture", "allow_picture",
            "rewrite_quick_checks");

    /**
     * The newest admin actions, newest first, for the CSV export (which is never filtered).
     * Removals by the background AI review show {@link #AI_REVIEW} as the admin.
     */
    public List<AdminAction> recentActions(int limit) {
        return recentActions(null, "%%", limit);
    }

    /**
     * The newest admin actions of one kind ({@code action}, one of {@link #ACTIONS}, or null for
     * all), whose admin, target or reason matches {@code pattern}, newest first. The admin is
     * matched as shown, so searching "AI review" finds the background review's removals. Missing
     * values (a deleted admin, no reason) count as empty text, so an empty search still lists them.
     */
    public List<AdminAction> recentActions(String action, String pattern, int limit) {
        String sql = """
                SELECT a.id, %1$s AS admin, a.action, a.target, a.reason, host(a.ip) AS ip, a.created_at
                FROM admin_actions a LEFT JOIN users u ON u.id = a.admin_id
                WHERE (CAST(? AS text) IS NULL OR a.action = ?)
                  AND (coalesce(%1$s, '') ILIKE ? ESCAPE '\\' OR a.target ILIKE ? ESCAPE '\\'
                       OR coalesce(a.reason, '') ILIKE ? ESCAPE '\\')
                ORDER BY a.created_at DESC, a.id DESC
                LIMIT ?
                """.formatted(ADMIN_LABEL);
        return query(sql, ps -> {
            ps.setString(1, action);
            ps.setString(2, action);
            for (int i = 3; i <= 5; i++) {
                ps.setString(i, pattern);
            }
            ps.setInt(6, limit);
        }, rs -> new AdminAction(rs.getLong("id"),
                rs.getString("admin"), rs.getString("action"), rs.getString("target"),
                rs.getString("reason"), rs.getString("ip"), rs.getObject("created_at", OffsetDateTime.class)));
    }

    /**
     * Adds a row to admin_actions inside the caller's transaction, so the change and its log entry
     * are saved together or not at all. A malformed IP is stored as null rather than making the
     * insert fail.
     */
    private static void logAction(Connection conn, long adminId, String adminIp, String action, String target,
                                  String reason) throws SQLException {
        update(conn, """
                INSERT INTO admin_actions (admin_id, ip, action, target, reason)
                VALUES (?, CAST(? AS inet), ?, ?, ?)
                """, ps -> {
            ps.setLong(1, adminId);
            ps.setString(2, ClientIp.normalize(adminIp));
            ps.setString(3, action);
            ps.setString(4, target);
            ps.setString(5, reason);
        });
    }

    /** Logs the topic as "name (#id)", like topic removals. */
    private static void logTopicAction(Connection conn, long adminId, String adminIp, String action, int topicId,
                                       String reason) throws SQLException {
        logTopicAction(conn, adminId, adminIp, action, topicId, null, reason);
    }

    /** Logs the topic as "name (#id)", plus " - Wikibooks" for one source's Quick read. */
    private static void logTopicAction(Connection conn, long adminId, String adminIp, String action, int topicId,
                                       Source source, String reason) throws SQLException {
        String suffix = source == null ? "" : " - " + source.displayName();
        update(conn, """
                INSERT INTO admin_actions (admin_id, ip, action, target, reason)
                SELECT ?, CAST(? AS inet), ?, left(name || ' (#' || id || ')' || ?, 100), ? FROM topics WHERE id = ?
                """, ps -> {
            ps.setLong(1, adminId);
            ps.setString(2, ClientIp.normalize(adminIp));
            ps.setString(3, action);
            ps.setString(4, suffix);
            ps.setString(5, reason);
            ps.setInt(6, topicId);
        });
    }

    /** Reads a JSON column we wrote ourselves; bad JSON there is a bug, so it isn't turned into a 4xx. */
    private static <T> T json(String text, TypeReference<T> type) {
        try {
            return MAPPER.readValue(text, type);
        } catch (JsonProcessingException e) {
            throw new RuntimeException(e);
        }
    }

    /** Logs the user as "username (#id)", so the log stays readable even if they're renamed. */
    private static void logUserAction(Connection conn, long adminId, String adminIp, String action, long userId,
                                      String reason) throws SQLException {
        update(conn, """
                INSERT INTO admin_actions (admin_id, ip, action, target, reason)
                SELECT ?, CAST(? AS inet), ?, username || ' (#' || id || ')', ? FROM users WHERE id = ?
                """, ps -> {
            ps.setLong(1, adminId);
            ps.setString(2, ClientIp.normalize(adminIp));
            ps.setString(3, action);
            ps.setString(4, reason);
            ps.setLong(5, userId);
        });
    }

    /** One row selected with {@link #USER_COLUMNS}. */
    private static AdminUser mapUser(ResultSet rs) throws SQLException {
        return new AdminUser(rs.getLong("id"), rs.getString("username"), rs.getString("email"),
                rs.getObject("created_at", OffsetDateTime.class), rs.getBoolean("is_admin"),
                rs.getObject("banned_at", OffsetDateTime.class), rs.getString("ban_reason"),
                rs.getString("signup_ip"), rs.getString("last_login_ip"),
                rs.getObject("last_login_at", OffsetDateTime.class));
    }

    /** Fills in a statement's {@code ?} placeholders. Like a lambda, but allowed to throw SQLException. */
    private interface Binder {
        /** Sets the parameters on {@code ps}. */
        void bind(PreparedStatement ps) throws SQLException;
    }

    /** Turns the current result row into an object. Like a lambda, but allowed to throw SQLException. */
    private interface RowMapper<T> {
        /** Reads the row the result set is on; doesn't move it. */
        T map(ResultSet rs) throws SQLException;
    }

    /** Runs a SELECT on its own pooled connection and maps every row. SQL errors become a 500. */
    private <T> List<T> query(String sql, Binder binder, RowMapper<T> mapper) {
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            binder.bind(ps);
            List<T> rows = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    rows.add(mapper.map(rs));
                }
            }
            return rows;
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    /** Runs a query (or a statement with RETURNING) on the caller's connection and maps every row. */
    private static <T> List<T> query(Connection conn, String sql, Binder binder, RowMapper<T> mapper)
            throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            binder.bind(ps);
            List<T> rows = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    rows.add(mapper.map(rs));
                }
            }
            return rows;
        }
    }

    /** Runs an INSERT, UPDATE or DELETE on the caller's connection. Returns how many rows changed. */
    private static int update(Connection conn, String sql, Binder binder) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            binder.bind(ps);
            return ps.executeUpdate();
        }
    }

    /** Runs {@code work} as one transaction (see {@link Database#inTransaction}). */
    private boolean inTransaction(Database.TransactionWork<Boolean> work) {
        return Database.inTransaction(dataSource, work);
    }
}
