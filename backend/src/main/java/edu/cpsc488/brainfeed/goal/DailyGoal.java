package edu.cpsc488.brainfeed.goal;

import java.util.List;

/**
 * The daily goal choices: learning actions per UTC day (what counts is in {@link LearningActions}).
 * The same four numbers are in the users_daily_goal_allowed CHECK in R__schema.sql and in
 * frontend/src/api/goal.ts; change all three together.
 */
public final class DailyGoal {

    /** A choice on the Account page. */
    public record Choice(int actions, String name) {
    }

    public static final List<Choice> CHOICES = List.of(
            new Choice(3, "Casual"),
            new Choice(5, "Regular"),
            new Choice(10, "Serious"),
            new Choice(20, "Intense"));

    /** What a new account starts with (the column's DEFAULT). */
    public static final int DEFAULT = 5;

    /** Static helpers only. */
    private DailyGoal() {
    }

    /** True for one of the four choices. */
    public static boolean isAllowed(int actions) {
        return CHOICES.stream().anyMatch(choice -> choice.actions() == actions);
    }
}
