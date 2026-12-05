package edu.cpsc488.brainfeed.flashcards;

import java.time.Duration;
import java.time.Instant;

/**
 * The Leitner box system for "My flashcards". Every card is in box 1 to 5. A new card starts in
 * box 1 and is due right away. "Got it" moves it up a box and "Still learning" sends it back to
 * box 1; either way its next review is the new box's interval from now. The intervals double, so a
 * card you keep knowing comes back less and less often (1, 2, 4, 8, then every 16 days).
 *
 * <p>Worked out here on the server, never sent by the browser, so nobody can push a card's
 * schedule around by editing a request.
 */
public final class Leitner {

    public static final int FIRST_BOX = 1;
    public static final int LAST_BOX = 5;
    // Days until the next review once a card is in box 1, 2, 3, 4 or 5.
    private static final int[] INTERVAL_DAYS = {1, 2, 4, 8, 16};

    /** Where a card goes after a review. */
    public record Next(int box, Instant dueAt) {
    }

    /** Static helpers only. */
    private Leitner() {
    }

    /** How long a card in this box waits before it's due again. */
    public static Duration interval(int box) {
        if (box < FIRST_BOX || box > LAST_BOX) {
            throw new IllegalArgumentException("No such box: " + box);
        }
        return Duration.ofDays(INTERVAL_DAYS[box - 1]);
    }

    /** The card's box and due time after "Got it" (true) or "Still learning" (false) at {@code now}. */
    public static Next review(int box, boolean gotIt, Instant now) {
        int next = gotIt ? Math.min(box + 1, LAST_BOX) : FIRST_BOX;
        return new Next(next, now.plus(interval(next)));
    }

    /** True if a card due at {@code dueAt} should be reviewed at {@code now}. */
    public static boolean isDue(Instant dueAt, Instant now) {
        return !dueAt.isAfter(now);
    }
}
