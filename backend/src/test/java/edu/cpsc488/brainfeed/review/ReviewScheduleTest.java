package edu.cpsc488.brainfeed.review;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

// The spacing rule on its own: 1 day, 3 days, then 7 days for good.
class ReviewScheduleTest {

    @Test
    void eachWrongRetryWaitsLongerUpToAWeek() {
        assertEquals(1, ReviewSchedule.daysUntilDue(1));
        assertEquals(3, ReviewSchedule.daysUntilDue(2));
        assertEquals(7, ReviewSchedule.daysUntilDue(3));
        assertEquals(7, ReviewSchedule.daysUntilDue(4));
        assertEquals(7, ReviewSchedule.daysUntilDue(ReviewSchedule.MAX_MISSES));
    }

    @Test
    void aFreshMissWaitsTenMinutes() {
        assertEquals(Duration.ofMinutes(10), ReviewSchedule.FIRST_REVIEW_AFTER);
    }

    @Test
    void noMissesIsABug() {
        assertThrows(IllegalArgumentException.class, () -> ReviewSchedule.daysUntilDue(0));
        assertThrows(IllegalArgumentException.class, () -> ReviewSchedule.daysUntilDue(-1));
    }
}
