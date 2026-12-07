package edu.cpsc488.brainfeed.progress;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Reads the leaderboard from {@code quiz_attempts} and {@code quiz_streaks} (R__schema.sql).
 *
 * <p>Ranks use standard competition ranking ("1, 2, 2, 4"): people with the same points share a
 * rank and the next rank skips ahead, like sports tables. It's what SQL's {@code RANK()} does,
 * and nobody's position depends on something they can't see. Ties are listed by username.
 * Banned users are left out before ranking, so they don't leave gaps. Only people with points in
 * the period are ranked.
 *
 * <p>Users who turned off "Show me on the leaderboard" (users.show_on_leaderboard, SECURITY.md
 * gap 15) are left out the same way, except from their own board: a hidden user sees the board
 * as it would be with them on it, so their rank means the same thing it always did, and nobody
 * else's rank or list changes because of it. Nothing on the board tells others they're there.
 */
public class LeaderboardRepository {

    /** How many rows the top list has. */
    public static final int TOP = 20;

    /**
     * One row of the board. Only the username, never the email or anything else about the account.
     *
     * @param rank    null when the user has no points in the period (so isn't ranked)
     * @param correct correct first answers in the period
     * @param streak  current streak in days, 0 if it ended before yesterday. A streak whose missed
     *                days are all covered by freezes it holds isn't 0: they'll be spent on its next
     *                answer (StreakFreezes), so the board shows what the user will see.
     */
    public record Entry(Integer rank, String username, long points, long correct, int streak) {
    }

    /** The top list and the viewer's own row for one period. {@code you} is null for guests. */
    public record Board(List<Entry> top, Entry you) {
    }

    // Everyone with points in the period, ranked, keeping the top TOP rows plus the viewer's.
    // Parameters: since, today - 1 (for streaks), the viewer's id, TOP, and the viewer's id again
    // (NULL for a guest, which matches nobody). position is the top list's order (rank, then username); usernames
    // are unique ignoring case, so it never ties.
    //
    // One query for both, since each pass sums every answer in the period. With 500,000 answers
    // the all-time top list and "your rank" took 33 + 32 ms as two queries, 35 ms as one. The
    // show_on_leaderboard check is on the users join, after the sum, so it adds next to nothing
    // (docs/database.md has the numbers).
    private static final String BOARD = """
            WITH scores AS (
                SELECT a.user_id, sum(a.points) AS points, count(*) FILTER (WHERE a.correct) AS correct
                FROM quiz_attempts a
                WHERE a.answered_at >= ?
                GROUP BY a.user_id
                HAVING sum(a.points) > 0
            )
            SELECT id, username, points, correct, streak, rank, position FROM (
                SELECT u.id, u.username, s.points, s.correct,
                       CASE WHEN st.last_day + st.freezes_held >= ? THEN st.current_days ELSE 0 END AS streak,
                       rank() OVER (ORDER BY s.points DESC) AS rank,
                       row_number() OVER (ORDER BY s.points DESC, lower(u.username)) AS position
                FROM scores s
                JOIN users u ON u.id = s.user_id
                LEFT JOIN quiz_streaks st ON st.user_id = s.user_id
                WHERE u.banned_at IS NULL AND (u.show_on_leaderboard OR u.id = ?)
            ) ranked
            WHERE position <= ? OR id = ?
            ORDER BY position
            """;

    private final DataSource dataSource;

    /** Wired up in App. */
    public LeaderboardRepository(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    /** Monday 00:00 UTC of the week {@code now} is in. "This week" counts points from then on. */
    public static Instant weekStart(Instant now) {
        return LocalDate.ofInstant(now, ZoneOffset.UTC)
                .with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
                .atStartOfDay(ZoneOffset.UTC)
                .toInstant();
    }

    /**
     * The top {@link #TOP} by points earned since {@code since} (Instant.EPOCH for all time), and
     * the user's own row ranked among everyone, so it works outside the top 20. {@code you} is null
     * for a guest (null userId) or a user who doesn't exist or is banned; someone with no points
     * gets rank null and 0 points.
     */
    public Board board(Instant since, LocalDate today, Long userId) {
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(BOARD)) {
            bind(ps, since, today);
            ps.setObject(3, userId, Types.BIGINT);
            ps.setInt(4, TOP);
            ps.setObject(5, userId, Types.BIGINT);
            List<Entry> top = new ArrayList<>();
            Entry you = null;
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Entry entry = new Entry(rs.getInt("rank"), rs.getString("username"), rs.getLong("points"),
                            rs.getLong("correct"), rs.getInt("streak"));
                    if (rs.getLong("position") <= TOP) {
                        top.add(entry);
                    }
                    if (userId != null && rs.getLong("id") == userId) {
                        you = entry;
                    }
                }
            }
            if (userId != null && you == null) {
                you = unranked(conn, userId, since, today).orElse(null);
            }
            return new Board(List.copyOf(top), you);
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    /** Whether the user shows on the leaderboard for others. False for a user that doesn't exist. */
    public boolean shownOnLeaderboard(long userId) {
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement("SELECT show_on_leaderboard FROM users WHERE id = ?")) {
            ps.setLong(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getBoolean(1);
            }
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    /** Turns "Show me on the leaderboard" on or off. Returns false if the user doesn't exist. */
    public boolean setShownOnLeaderboard(long userId, boolean show) {
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement("UPDATE users SET show_on_leaderboard = ? WHERE id = ?")) {
            ps.setBoolean(1, show);
            ps.setLong(2, userId);
            return ps.executeUpdate() == 1;
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    /** Just the top list of {@link #board}. */
    public List<Entry> top(Instant since, LocalDate today) {
        return board(since, today, null).top();
    }

    /** Just the user's own row of {@link #board}. */
    public Optional<Entry> forUser(long userId, Instant since, LocalDate today) {
        return Optional.ofNullable(board(since, today, userId).you());
    }

    // Not on the board in this period: still show their correct answers (wrong-only weeks are 0)
    // and streak, so the card isn't blank.
    private static Optional<Entry> unranked(Connection conn, long userId, Instant since, LocalDate today)
            throws SQLException {
        String sql = """
                SELECT u.username,
                       (SELECT count(*) FROM quiz_attempts a
                        WHERE a.user_id = u.id AND a.correct AND a.answered_at >= ?) AS correct,
                       (SELECT CASE WHEN st.last_day + st.freezes_held >= ? THEN st.current_days ELSE 0 END
                        FROM quiz_streaks st WHERE st.user_id = u.id) AS streak
                FROM users u WHERE u.id = ? AND u.banned_at IS NULL
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            bind(ps, since, today);
            ps.setLong(3, userId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                return Optional.of(new Entry(null, rs.getString("username"), 0, rs.getLong("correct"), rs.getInt("streak")));
            }
        }
    }

    /** Sets the parameters BOARD and unranked share: the period start, then yesterday (streak cutoff). */
    private static void bind(PreparedStatement ps, Instant since, LocalDate today) throws SQLException {
        ps.setObject(1, since.atOffset(ZoneOffset.UTC));
        ps.setObject(2, today.minusDays(1));
    }
}
