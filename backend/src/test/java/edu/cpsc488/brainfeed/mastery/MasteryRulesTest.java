package edu.cpsc488.brainfeed.mastery;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

// The level thresholds and how checkpoint and placement questions are picked, without a database.
class MasteryRulesTest {

    static final Instant NOW = Instant.parse("2026-12-06T12:00:00Z");

    static MasteryRules.Candidate missed(String video, int index, int minutesAgo) {
        return new MasteryRules.Candidate(video, index, 0, NOW.minus(Duration.ofMinutes(minutesAgo)));
    }

    static MasteryRules.Candidate answered(String video, int index, int minutesAgo) {
        return new MasteryRules.Candidate(video, index, 1, NOW.minus(Duration.ofMinutes(minutesAgo)));
    }

    static MasteryRules.Candidate fresh(String video, int index) {
        return new MasteryRules.Candidate(video, index, 2, null);
    }

    @Test
    void eachLevelNeedsMoreAnswersAndVideos() {
        assertEquals(3, MasteryRules.rightNeeded(1));
        assertEquals(12, MasteryRules.rightNeeded(4));
        assertEquals(2, MasteryRules.videosNeeded(1));
        assertEquals(5, MasteryRules.videosNeeded(4));
    }

    @Test
    void atMostOneWrongPasses() {
        assertTrue(MasteryRules.passed(5, 0));
        assertTrue(MasteryRules.passed(5, 1));
        assertFalse(MasteryRules.passed(5, 2));
        // a dropped question: graded on the four left
        assertTrue(MasteryRules.passed(4, 1));
        assertFalse(MasteryRules.passed(4, 2));
        // nothing left to grade is never a pass
        assertFalse(MasteryRules.passed(0, 0));
    }

    @Test
    void needsPracticeAfterThreeWeeks() {
        assertFalse(MasteryRules.needsPractice(NOW.minus(Duration.ofDays(20)), NOW));
        assertFalse(MasteryRules.needsPractice(NOW.minus(Duration.ofDays(21)), NOW));
        assertTrue(MasteryRules.needsPractice(NOW.minus(Duration.ofDays(22)), NOW));
        assertFalse(MasteryRules.needsPractice(null, NOW));
    }

    @Test
    void minutesLeftRoundsUpAndNeverSaysZero() {
        assertEquals(60, MasteryRules.minutesLeft(NOW.plus(Duration.ofMinutes(60)), NOW));
        assertEquals(2, MasteryRules.minutesLeft(NOW.plus(Duration.ofSeconds(61)), NOW));
        assertEquals(1, MasteryRules.minutesLeft(NOW.plus(Duration.ofSeconds(5)), NOW));
        assertEquals(1, MasteryRules.minutesLeft(NOW.minus(Duration.ofSeconds(5)), NOW));
        assertEquals("1 minute", MasteryRules.minutes(1));
        assertEquals("12 minutes", MasteryRules.minutes(12));
    }

    @Test
    void missedQuestionsComeFirstThenTheOldestThenNewOnes() {
        List<MasteryRules.Pick> picks = MasteryRules.pick(List.of(
                fresh("videoAAAAAAA", 2), answered("videoAAAAAAA", 0, 10), missed("videoAAAAAAA", 1, 5),
                fresh("videoBBBBBBB", 1), answered("videoBBBBBBB", 0, 50), fresh("videoBBBBBBB", 2)));
        assertEquals(List.of(
                // round one: one per video, best first
                new MasteryRules.Pick("videoAAAAAAA", 1),
                new MasteryRules.Pick("videoBBBBBBB", 0),
                // round two: a second from each, in the same order
                new MasteryRules.Pick("videoAAAAAAA", 0),
                new MasteryRules.Pick("videoBBBBBBB", 1),
                // round three
                new MasteryRules.Pick("videoAAAAAAA", 2)), picks);
    }

    @Test
    void questionsAreSpreadAcrossVideos() {
        List<MasteryRules.Candidate> candidates = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            candidates.add(missed("videoAAAAAAA", i, 100 - i));
        }
        candidates.add(fresh("videoBBBBBBB", 0));
        candidates.add(fresh("videoCCCCCCC", 0));
        Map<String, Integer> perVideo = new HashMap<>();
        MasteryRules.pick(candidates).forEach(p -> perVideo.merge(p.youtubeId(), 1, Integer::sum));
        // all three videos are used even though video A's misses come first
        assertEquals(Map.of("videoAAAAAAA", 3, "videoBBBBBBB", 1, "videoCCCCCCC", 1), perVideo);
    }

    @Test
    void theSameDataAlwaysGivesTheSameCheckpoint() {
        List<MasteryRules.Candidate> candidates = new ArrayList<>(List.of(
                fresh("videoAAAAAAA", 0), fresh("videoAAAAAAA", 1), fresh("videoAAAAAAA", 2),
                fresh("videoBBBBBBB", 0), fresh("videoBBBBBBB", 1), fresh("videoBBBBBBB", 2)));
        List<MasteryRules.Pick> first = MasteryRules.pick(candidates);
        Collections.reverse(candidates);
        assertEquals(first, MasteryRules.pick(candidates));
        assertEquals(5, first.size());
    }

    @Test
    void tooFewQuestionsOrOneVideoGivesNothing() {
        // four questions
        assertTrue(MasteryRules.pick(List.of(fresh("videoAAAAAAA", 0), fresh("videoAAAAAAA", 1),
                fresh("videoBBBBBBB", 0), fresh("videoBBBBBBB", 1))).isEmpty());
        // five questions, but all from one video
        List<MasteryRules.Candidate> oneVideo = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            oneVideo.add(fresh("videoAAAAAAA", i));
        }
        assertTrue(MasteryRules.pick(oneVideo).isEmpty());
        assertTrue(MasteryRules.pick(List.of()).isEmpty());
    }

    @Test
    void aRepeatedCandidateCountsOnce() {
        assertTrue(MasteryRules.pick(List.of(fresh("videoAAAAAAA", 0), fresh("videoAAAAAAA", 0),
                fresh("videoAAAAAAA", 1), fresh("videoBBBBBBB", 0), fresh("videoBBBBBBB", 1))).isEmpty());
    }
    static MasteryRules.Candidate unseen(String video, int index) {
        return new MasteryRules.Candidate(video, index, 0, null);
    }

    static MasteryRules.Candidate seen(String video, int index) {
        return new MasteryRules.Candidate(video, index, 1, null);
    }

    /** Three questions in each of {@code videos} videos named videoA..., none seen. */
    static List<MasteryRules.Candidate> unseenQuizzes(int videos) {
        List<MasteryRules.Candidate> candidates = new ArrayList<>();
        for (int v = 0; v < videos; v++) {
            for (int q = 0; q < 3; q++) {
                candidates.add(unseen("video" + (char) ('A' + v) + "AAAAAA", q));
            }
        }
        return candidates;
    }

    @Test
    void aPlacementIsFiveQuestionsOverAtLeastThreeVideos() {
        for (long seed = 0; seed < 20; seed++) {
            List<MasteryRules.Pick> picks = MasteryRules.pickPlacement(unseenQuizzes(3), new Random(seed));
            assertEquals(5, picks.size());
            assertEquals(5, Set.copyOf(picks).size());
            assertEquals(3, picks.stream().map(MasteryRules.Pick::youtubeId).distinct().count());
        }
    }

    @Test
    void twoVideosAreNotEnoughForAPlacement() {
        assertTrue(MasteryRules.pickPlacement(unseenQuizzes(2), new Random(1)).isEmpty());
        // three videos but only four questions between them
        assertTrue(MasteryRules.pickPlacement(List.of(unseen("videoAAAAAAA", 0), unseen("videoBBBBBBB", 0),
                unseen("videoCCCCCCC", 0), unseen("videoCCCCCCC", 1)), new Random(1)).isEmpty());
    }

    @Test
    void unseenQuestionsComeBeforeSeenOnes() {
        List<MasteryRules.Candidate> candidates = new ArrayList<>(unseenQuizzes(5));
        for (int v = 0; v < 5; v++) {
            candidates.add(seen("video" + (char) ('A' + v) + "AAAAAA", 3));
        }
        for (long seed = 0; seed < 20; seed++) {
            MasteryRules.pickPlacement(candidates, new Random(seed))
                    .forEach(p -> assertTrue(p.questionIndex() < 3, "a seen question was picked: " + p));
        }
    }

    @Test
    void placementsAreDrawnAtRandom() {
        Set<List<MasteryRules.Pick>> draws = new HashSet<>();
        for (long seed = 0; seed < 10; seed++) {
            draws.add(MasteryRules.pickPlacement(unseenQuizzes(6), new Random(seed)));
        }
        assertTrue(draws.size() > 1);
        // the same draw for the same random numbers, so a test can pin one down
        assertEquals(MasteryRules.pickPlacement(unseenQuizzes(6), new Random(7)),
                MasteryRules.pickPlacement(unseenQuizzes(6), new Random(7)));
    }
}
