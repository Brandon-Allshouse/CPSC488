package edu.cpsc488.brainfeed.mastery;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

// What each placement on offer shows, worked out without a database.
class PlacementTest {

    static final Instant NOW = MasteryRulesTest.NOW;

    /** Algebra 2 under Math. */
    static Placement.Row row(int level, int quizVideos, int quizQuestions, Instant lastStartedAt) {
        return new Placement.Row(25, "Algebra 2", 1, "Math", null, null, level, quizVideos, quizQuestions, lastStartedAt);
    }

    @Test
    void threeVideosWithQuizzesMakeItReady() {
        Placement placement = Placement.of(row(0, 3, 9, null), null, NOW);
        assertEquals("ready", placement.status());
        assertTrue(placement.ready());
        assertEquals("Answer 5 questions from videos in Algebra 2. Get 4 right to go straight to level 2.", placement.hint());
        assertEquals(1, placement.subjectId());
        assertEquals("Math", placement.subject());
        assertEquals(3, placement.videos());
        assertEquals(3, placement.videosNeeded());
        assertNull(placement.retryAt());
    }

    @Test
    void fewerThanThreeVideosSaysWhatsMissing() {
        Placement placement = Placement.of(row(1, 2, 10, null), null, NOW);
        assertEquals("needs_videos", placement.status());
        assertFalse(placement.ready());
        assertEquals("A placement needs quizzes from 3 videos in Algebra 2, and only 2 videos have one so far. "
                + "More are written as its videos come up in the feed.", placement.hint());
        assertEquals("A placement needs quizzes from 3 videos in Algebra 2, and only 1 video has one so far. "
                + "More are written as its videos come up in the feed.", Placement.needsVideosHint("Algebra 2", 1));
        assertTrue(Placement.needsVideosHint("Algebra 2", 0).contains("none of its videos has one yet"));
    }

    @Test
    void threeVideosButTooFewQuestionsSaysSo() {
        Placement placement = Placement.of(row(0, 3, 4, null), null, NOW);
        assertEquals("needs_videos", placement.status());
        assertTrue(placement.hint().startsWith("A placement needs 5 quiz questions from videos in Algebra 2"), placement.hint());
    }

    @Test
    void onePlacementADayPassedOrNot() {
        Placement waiting = Placement.of(row(1, 5, 15, NOW.minus(Duration.ofHours(3))), null, NOW);
        assertEquals("wait", waiting.status());
        assertEquals(NOW.plus(Duration.ofHours(21)), waiting.retryAt());
        assertEquals("You can take another Algebra 2 placement in 21 hours.", waiting.hint());

        Placement nextDay = Placement.of(row(1, 5, 15, NOW.minus(Duration.ofHours(24))), null, NOW);
        assertEquals("ready", nextDay.status());
        assertNull(nextDay.retryAt());
    }

    @Test
    void anOpenPlacementSaysSo() {
        Placement placement = Placement.of(row(0, 5, 15, NOW.minus(Duration.ofMinutes(5))), 25, NOW);
        assertEquals("open", placement.status());
        assertEquals("Your Algebra 2 placement is open. Pick up where you left off.", placement.hint());
    }

    @Test
    void aThirdLevelTopicSitsUnderItsSubject() {
        Placement placement = Placement.of(new Placement.Row(50, "CISSP", 40, "Security Certifications", 30,
                "Cybersecurity", 0, 3, 9, null), null, NOW);
        assertEquals(30, placement.subjectId());
        assertEquals("Cybersecurity", placement.subject());
        assertEquals("Security Certifications", placement.parent());
    }

    @Test
    void timeLeftIsInHoursUntilTheLastHour() {
        assertEquals("21 hours", Placement.timeLeft(NOW.plus(Duration.ofHours(21)), NOW));
        assertEquals("2 hours", Placement.timeLeft(NOW.plus(Duration.ofMinutes(61)), NOW));
        assertEquals("1 hour", Placement.timeLeft(NOW.plus(Duration.ofMinutes(60)), NOW));
        assertEquals("59 minutes", Placement.timeLeft(NOW.plus(Duration.ofMinutes(59)), NOW));
        assertEquals("1 minute", Placement.timeLeft(NOW.plus(Duration.ofSeconds(20)), NOW));
    }
}
