package edu.cpsc488.brainfeed.progress;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

/**
 * Streak freezes. The streak itself doesn't change meaning (days in a row, UTC, with at least one
 * right first answer); a freeze covers one missed day so the streak goes on. You earn one each
 * time your streak reaches a multiple of {@link #EARN_EVERY_DAYS} days and hold at most
 * {@link #MAX_HELD}.
 *
 * <p>Nothing runs at midnight. Freezes are spent lazily, the next time the streak is touched (an
 * answer, or reading the daily goal), by {@link #apply}. It spends one per missed day, oldest
 * first, as if it had run each midnight, so the result is the same whenever it runs: when there
 * are enough freezes the streak goes on, otherwise the freezes held are spent and the streak still
 * ends. A frozen day keeps the streak alive but doesn't add to it.
 */
public final class StreakFreezes {

    public static final int EARN_EVERY_DAYS = 7;
    public static final int MAX_HELD = 2;

    /**
     * What the missed days since the streak's last day do.
     *
     * @param frozenDays the days a freeze is spent on, oldest first (empty when nothing was missed)
     * @param saved      true when every missed day is covered, so the streak goes on
     */
    public record Plan(List<LocalDate> frozenDays, boolean saved) {
    }

    /** Static helpers only. */
    private StreakFreezes() {
    }

    /**
     * Works out which days to freeze. {@code lastDay} is the streak's last counted day (answered
     * or frozen). The missed days are the whole days between it and {@code today}: today isn't
     * over yet, so it's never missed. A clock that went backwards misses nothing.
     */
    public static Plan plan(LocalDate lastDay, int held, LocalDate today) {
        long missed = ChronoUnit.DAYS.between(lastDay, today) - 1;
        if (missed <= 0) {
            return new Plan(List.of(), true);
        }
        int use = (int) Math.min(missed, Math.max(held, 0));
        List<LocalDate> days = new ArrayList<>(use);
        for (int i = 1; i <= use; i++) {
            days.add(lastDay.plusDays(i));
        }
        return new Plan(List.copyOf(days), use == missed);
    }

    /**
     * Whether a streak with this last day and these freezes is still going today, before
     * {@link #apply} has run. Same rule as LeaderboardRepository's SQL
     * ({@code last_day + freezes_held >= yesterday}), so a streak a freeze will save never shows as 0.
     */
    public static boolean isAlive(LocalDate lastDay, int held, LocalDate today) {
        return !lastDay.plusDays(Math.max(held, 0)).isBefore(today.minusDays(1));
    }

    /**
     * Spends the user's freezes on the days they missed, if any. Call it inside a transaction that
     * already holds the user's row lock (the order every streak change takes, so it can't
     * deadlock); the streak row is locked too, so two requests can't spend the same freeze. Moving
     * last_day onto the last frozen day is what keeps the streak going: an answer today then counts
     * as the next day in a row.
     *
     * @return the days frozen now (empty when nothing changed)
     */
    public static List<LocalDate> apply(Connection conn, long userId, LocalDate today) throws SQLException {
        LocalDate lastDay;
        int held;
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT last_day, freezes_held FROM quiz_streaks WHERE user_id = ? FOR UPDATE")) {
            ps.setLong(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return List.of();
                }
                lastDay = rs.getObject("last_day", LocalDate.class);
                held = rs.getInt("freezes_held");
            }
        }
        Plan plan = plan(lastDay, held, today);
        if (plan.frozenDays().isEmpty()) {
            return List.of();
        }
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO streak_freezes_used (user_id, day) VALUES (?, ?) ON CONFLICT DO NOTHING")) {
            for (LocalDate day : plan.frozenDays()) {
                ps.setLong(1, userId);
                ps.setObject(2, day);
                ps.addBatch();
            }
            ps.executeBatch();
        }
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE quiz_streaks SET freezes_held = freezes_held - ?, last_day = ? WHERE user_id = ?")) {
            ps.setInt(1, plan.frozenDays().size());
            ps.setObject(2, plan.frozenDays().get(plan.frozenDays().size() - 1));
            ps.setLong(3, userId);
            ps.executeUpdate();
        }
        return plan.frozenDays();
    }
}
