package edu.cpsc488.brainfeed.flashcards;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LeitnerTest {

    static final Instant NOW = Instant.parse("2026-12-04T12:00:00Z");

    @Test
    void theIntervalsDoubleFromOneDayToSixteen() {
        assertEquals(Duration.ofDays(1), Leitner.interval(1));
        assertEquals(Duration.ofDays(2), Leitner.interval(2));
        assertEquals(Duration.ofDays(4), Leitner.interval(3));
        assertEquals(Duration.ofDays(8), Leitner.interval(4));
        assertEquals(Duration.ofDays(16), Leitner.interval(5));
        assertThrows(IllegalArgumentException.class, () -> Leitner.interval(0));
        assertThrows(IllegalArgumentException.class, () -> Leitner.interval(6));
    }

    @Test
    void gotItMovesTheCardUpABox() {
        Leitner.Next next = Leitner.review(1, true, NOW);
        assertEquals(2, next.box());
        assertEquals(NOW.plus(Duration.ofDays(2)), next.dueAt());
        assertEquals(4, Leitner.review(3, true, NOW).box());
    }

    @Test
    void theLastBoxIsAsHighAsItGoes() {
        Leitner.Next next = Leitner.review(5, true, NOW);
        assertEquals(5, next.box());
        assertEquals(NOW.plus(Duration.ofDays(16)), next.dueAt());
    }

    @Test
    void stillLearningSendsTheCardBackToBoxOne() {
        for (int box = 1; box <= 5; box++) {
            Leitner.Next next = Leitner.review(box, false, NOW);
            assertEquals(1, next.box());
            assertEquals(NOW.plus(Duration.ofDays(1)), next.dueAt());
        }
    }

    @Test
    void aCardIsDueFromItsDueTimeOn() {
        assertTrue(Leitner.isDue(NOW, NOW));
        assertTrue(Leitner.isDue(NOW.minusSeconds(1), NOW));
        assertFalse(Leitner.isDue(NOW.plusSeconds(1), NOW));
    }

    @Test
    void knowingACardEveryTimeTakesItToTheLastBoxInFourReviews() {
        int box = 1;
        Instant at = NOW;
        for (int i = 0; i < 4; i++) {
            Leitner.Next next = Leitner.review(box, true, at);
            box = next.box();
            at = next.dueAt();
        }
        assertEquals(5, box);
        // 2 + 4 + 8 + 16 days of waiting along the way
        assertEquals(NOW.plus(Duration.ofDays(30)), at);
    }
}
