package edu.cpsc488.brainfeed.mastery;

import edu.cpsc488.brainfeed.feed.FeedBoost;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

// Which topics bring videos forward in the feed, and what their cards say, without a database.
class FeedBoostsTest {

    static final Instant NOW = MasteryRulesTest.NOW;
    static final Instant HOUR_AGO = NOW.minus(Duration.ofHours(1));

    /** Algebra 2 at level 1 (needs 3 right answers in 2 videos), last practiced an hour ago. */
    static TopicProgress levelOne(int right, int videos, int quizVideos, int quizQuestions) {
        return TopicProgress.of(new TopicProgress.Row(25, "Algebra 2", 1, "Math", null, null, HOUR_AGO, HOUR_AGO, videos,
                null, null, null, quizVideos, quizQuestions, right), null, NOW);
    }

    @Test
    void aTopicThatNeedsPracticeBringsAnyOfItsVideos() {
        Instant longAgo = NOW.minus(Duration.ofDays(30));
        TopicProgress quiet = TopicProgress.of(new TopicProgress.Row(25, "Algebra 2", 1, "Math", null, null, longAgo,
                longAgo, 4, 3, longAgo, null, 4, 12, 1), null, NOW);
        assertEquals(Optional.of(new FeedBoost(25, "Practice: Algebra 2", false, 1)), FeedBoosts.of(quiet));
    }

    @Test
    void halfwayToTheCheckpointBringsItsVideos() {
        // 2 of 3 right answers, 1 of 2 videos: locked, past halfway
        assertEquals(Optional.of(new FeedBoost(25, "Toward level 2", false, 1)), FeedBoosts.of(levelOne(2, 1, 1, 3)));
    }

    @Test
    void lessThanHalfwayBringsNothing() {
        // 1 of 3 right answers
        assertTrue(FeedBoosts.of(levelOne(1, 1, 1, 3)).isEmpty());
    }

    @Test
    void enoughRightAnswersButTooFewVideosBringsNewVideosFirst() {
        // 3 of 3 right answers, all in 1 video: only an answer in another video unlocks it
        assertEquals(Optional.of(new FeedBoost(25, "Toward level 2", true, FeedBoosts.NEW_VIDEOS_WEIGHT)),
                FeedBoosts.of(levelOne(3, 1, 1, 3)));
    }

    @Test
    void anUnlockedCheckpointWithTooFewQuestionsBringsNewVideosFirst() {
        TopicProgress needsVideos = levelOne(3, 2, 2, 4);
        assertEquals("needs_videos", needsVideos.status());
        assertEquals(Optional.of(new FeedBoost(25, "Toward level 2", true, FeedBoosts.NEW_VIDEOS_WEIGHT)),
                FeedBoosts.of(needsVideos));
    }

    @Test
    void aReadyCheckpointOrTheTopLevelBringsNothing() {
        TopicProgress ready = levelOne(3, 2, 2, 6);
        assertEquals("ready", ready.status());
        assertTrue(FeedBoosts.of(ready).isEmpty());

        TopicProgress top = TopicProgress.of(new TopicProgress.Row(25, "Algebra 2", 1, "Math", null, null, HOUR_AGO,
                HOUR_AGO, 9, 5, HOUR_AGO, null, 9, 27, 0), null, NOW);
        assertEquals("top", top.status());
        assertTrue(FeedBoosts.of(top).isEmpty());
    }
}
