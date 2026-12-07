package edu.cpsc488.brainfeed.mastery;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

// What each topic shows: level, progress, status and the hint, worked out without a database.
class TopicProgressTest {

    static final Instant NOW = MasteryRulesTest.NOW;
    static final Instant HOUR_AGO = NOW.minus(Duration.ofHours(1));

    /** Algebra 2 under Math, with no stored level. */
    static TopicProgress.Row levelOne(int rightSince, int videosRight, int quizQuestions, int quizVideos) {
        return new TopicProgress.Row(7, "Algebra 2", 1, "Math", null, null, HOUR_AGO, HOUR_AGO, videosRight,
                null, null, null, quizVideos, quizQuestions, rightSince);
    }

    static TopicProgress.Row stored(int level, Instant reachedAt, Instant failedAt, int rightSince, int videosRight) {
        return new TopicProgress.Row(7, "Algebra 2", 1, "Math", null, null, HOUR_AGO, HOUR_AGO, videosRight,
                level, reachedAt, failedAt, 10, 30, rightSince);
    }

    @Test
    void theFirstRightAnswerIsLevelOne() {
        TopicProgress progress = TopicProgress.of(levelOne(1, 1, 3, 1), null, NOW);
        assertEquals(1, progress.level());
        assertEquals(2, progress.nextLevel());
        assertEquals(1, progress.rightAnswers());
        assertEquals(3, progress.rightNeeded());
        assertEquals(1, progress.videos());
        assertEquals(2, progress.videosNeeded());
        assertEquals("locked", progress.status());
        assertEquals("Get 2 more right answers, including a right answer in 1 more video to unlock the level 2 checkpoint.",
                progress.hint());
        assertEquals(1, progress.subjectId());
        assertEquals("Math", progress.subject());
        assertNull(progress.parent());
    }

    @Test
    void hintsSayOnlyWhatIsMissing() {
        assertEquals("Get 1 more right answer to unlock the level 2 checkpoint.",
                TopicProgress.of(levelOne(2, 2, 6, 2), null, NOW).hint());
        assertEquals("Get a right answer in 1 more video to unlock the level 2 checkpoint.",
                TopicProgress.of(levelOne(5, 1, 6, 2), null, NOW).hint());
        // more videos missing than answers: the videos cover both
        assertEquals("Get right answers in 3 more videos to unlock the level 4 checkpoint.",
                TopicProgress.of(stored(3, HOUR_AGO, null, 8, 1), null, NOW).hint());
    }

    @Test
    void enoughAnswersAndVideosMakeItReady() {
        TopicProgress progress = TopicProgress.of(levelOne(3, 2, 6, 2), null, NOW);
        assertEquals("ready", progress.status());
        assertTrue(progress.ready());
        assertTrue(progress.hint().contains("level 2 checkpoint is ready"));
    }

    @Test
    void tooFewQuestionsToDrawFromAsksForAnotherVideo() {
        // unlocked, but the two quizzes only hold 4 questions between them
        TopicProgress progress = TopicProgress.of(levelOne(3, 2, 4, 2), null, NOW);
        assertEquals("needs_videos", progress.status());
        assertEquals("Watch one more video in Algebra 2 and answer its quiz to unlock this checkpoint.", progress.hint());
        assertFalse(progress.ready());
    }

    @Test
    void aFailWaitsAnHour() {
        Instant failed = NOW.minus(Duration.ofMinutes(20));
        TopicProgress progress = TopicProgress.of(stored(1, HOUR_AGO, failed, 3, 2), null, NOW);
        assertEquals("cooldown", progress.status());
        assertEquals(failed.plus(Duration.ofHours(1)), progress.retryAt());
        assertEquals("You can try the level 2 checkpoint again in 40 minutes.", progress.hint());

        TopicProgress later = TopicProgress.of(stored(1, HOUR_AGO, NOW.minus(Duration.ofMinutes(61)), 3, 2), null, NOW);
        assertEquals("ready", later.status());
        assertNull(later.retryAt());
    }

    @Test
    void theOpenCheckpointShowsAsOpen() {
        assertEquals("open", TopicProgress.of(levelOne(3, 2, 6, 2), 7, NOW).status());
        assertEquals("ready", TopicProgress.of(levelOne(3, 2, 6, 2), 8, NOW).status());
    }

    @Test
    void levelFiveIsTheTop() {
        TopicProgress progress = TopicProgress.of(stored(5, HOUR_AGO, null, 0, 6), null, NOW);
        assertEquals("top", progress.status());
        assertNull(progress.nextLevel());
        assertFalse(progress.ready());
    }

    @Test
    void threeQuietWeeksNeedPracticeButKeepTheLevel() {
        Instant old = NOW.minus(Duration.ofDays(30));
        TopicProgress.Row row = new TopicProgress.Row(7, "Algebra 2", 1, "Math", null, null, old, old, 3,
                3, old, null, 3, 9, 0);
        TopicProgress progress = TopicProgress.of(row, null, NOW);
        assertTrue(progress.needsPractice());
        assertEquals(3, progress.level());
        assertEquals(old, progress.lastPracticed());

        // a recent pass counts as practice
        TopicProgress.Row passed = new TopicProgress.Row(7, "Algebra 2", 1, "Math", null, null, old, old, 3,
                3, NOW.minus(Duration.ofDays(2)), null, 3, 9, 0);
        assertFalse(TopicProgress.of(passed, null, NOW).needsPractice());
    }

    @Test
    void aThirdLevelTopicGroupsUnderItsSubject() {
        TopicProgress.Row row = new TopicProgress.Row(50, "CISSP", 40, "Security Certifications", 30, "Cybersecurity",
                HOUR_AGO, HOUR_AGO, 1, null, null, null, 1, 3, 1);
        TopicProgress progress = TopicProgress.of(row, null, NOW);
        assertEquals(30, progress.subjectId());
        assertEquals("Cybersecurity", progress.subject());
        assertEquals("Security Certifications", progress.parent());
    }

    @Test
    void aSubjectIsItsOwnGroup() {
        TopicProgress.Row row = new TopicProgress.Row(1, "Math", null, null, null, null,
                HOUR_AGO, HOUR_AGO, 1, null, null, null, 1, 3, 1);
        TopicProgress progress = TopicProgress.of(row, null, NOW);
        assertEquals(1, progress.subjectId());
        assertEquals("Math", progress.subject());
    }
}
