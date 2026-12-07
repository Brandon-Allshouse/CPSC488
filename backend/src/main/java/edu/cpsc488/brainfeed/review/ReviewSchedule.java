package edu.cpsc488.brainfeed.review;

import java.time.Duration;

/**
 * When a missed question comes back for review. A fresh miss waits {@link #FIRST_REVIEW_AFTER},
 * so the feed doesn't ask again what someone got wrong a moment ago. After that, each wrong retry
 * pushes it further out: 1 day, then 3, then every 7 days. A right retry clears it for good.
 *
 * <p>Worked out on the server (MissedQuestionRepository), never taken from the browser, so nobody
 * can move a question's schedule by editing a request.
 */
public final class ReviewSchedule {

    /** How old a miss has to be before it's first due. */
    public static final Duration FIRST_REVIEW_AFTER = Duration.ofMinutes(10);
    /** The count stops here (the CHECK on missed_question_schedule.misses matches). */
    public static final int MAX_MISSES = 1000;
    // Days until the next review after the 1st, 2nd and 3rd-or-later wrong retry.
    private static final int[] GAP_DAYS = {1, 3, 7};

    /** Static helpers only. */
    private ReviewSchedule() {
    }

    /** Days until a question is due again, after its {@code misses}-th wrong retry (1 or more). */
    public static int daysUntilDue(int misses) {
        if (misses < 1) {
            throw new IllegalArgumentException("misses must be at least 1: " + misses);
        }
        return GAP_DAYS[Math.min(misses, GAP_DAYS.length) - 1];
    }
}
