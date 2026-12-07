package edu.cpsc488.brainfeed.goal;

import edu.cpsc488.brainfeed.db.Database;
import edu.cpsc488.brainfeed.progress.StreakFreezes;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The daily goal ({@code users.daily_goal}), today's learning actions ({@link LearningActions}) and
 * the streak with its freezes ({@code quiz_streaks}, {@code streak_freezes_used}). Every query is
 * scoped to the user id from the session.
 */
public class GoalRepository {

    /** How far back "Freeze used on ..." looks, and how many it lists at most. */
    public static final int RECENT_FREEZE_DAYS = 30;
    public static final int RECENT_FREEZE_LIMIT = 5;

    /**
     * Where the user is today.
     *
     * @param streak       days in a row with a right first answer, 0 once it has ended
     * @param freezesUsed  days a freeze was spent on in the last {@link #RECENT_FREEZE_DAYS} days, newest first
     */
    public record Status(LocalDate today, int dailyGoal, int doneToday, int streak, int freezesHeld,
                         List<LocalDate> freezesUsed) {
        public boolean met() {
            return doneToday >= dailyGoal;
        }
    }

    private final DataSource dataSource;

    /** Wired up in App. */
    public GoalRepository(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    /**
     * The user's goal, today's count and streak. Empty if the user doesn't exist (deleted while the
     * page was open).
     *
     * <p>Spends any freezes owed first ({@link StreakFreezes#apply}), so "Freeze used on ..." shows
     * up without waiting for the next answer. That's a write, so it runs in one transaction that
     * locks the user's row first, like recording an answer does: a read and an answer at the same
     * moment take turns and can't spend the same freeze twice.
     */
    public Optional<Status> status(long userId, LocalDate today) {
        return Database.inTransaction(dataSource, conn -> {
            Integer goal = lockUser(conn, userId);
            if (goal == null) {
                return Optional.empty();
            }
            StreakFreezes.apply(conn, userId, today);
            int streak = 0;
            int held = 0;
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT current_days, last_day, freezes_held FROM quiz_streaks WHERE user_id = ?")) {
                ps.setLong(1, userId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        held = rs.getInt("freezes_held");
                        if (StreakFreezes.isAlive(rs.getObject("last_day", LocalDate.class), held, today)) {
                            streak = rs.getInt("current_days");
                        }
                    }
                }
            }
            return Optional.of(new Status(today, goal, LearningActions.count(conn, userId, today), streak, held,
                    recentFreezes(conn, userId, today)));
        });
    }

    /** Saves the user's daily goal (the caller checks it's one of {@link DailyGoal#CHOICES}). False if the user is gone. */
    public boolean setGoal(long userId, int dailyGoal) {
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement("UPDATE users SET daily_goal = ? WHERE id = ?")) {
            ps.setInt(1, dailyGoal);
            ps.setLong(2, userId);
            return ps.executeUpdate() == 1;
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    /** Locks the user's row until commit and returns their goal, or null if there's no such user. */
    private static Integer lockUser(Connection conn, long userId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("SELECT daily_goal FROM users WHERE id = ? FOR NO KEY UPDATE")) {
            ps.setLong(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : null;
            }
        }
    }

    private static List<LocalDate> recentFreezes(Connection conn, long userId, LocalDate today) throws SQLException {
        String sql = "SELECT day FROM streak_freezes_used WHERE user_id = ? AND day >= ? ORDER BY day DESC LIMIT ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            ps.setObject(2, today.minusDays(RECENT_FREEZE_DAYS));
            ps.setInt(3, RECENT_FREEZE_LIMIT);
            List<LocalDate> days = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    days.add(rs.getObject(1, LocalDate.class));
                }
            }
            return List.copyOf(days);
        }
    }
}
