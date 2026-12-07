package edu.cpsc488.brainfeed.mastery;

import edu.cpsc488.brainfeed.db.TestDatabase;
import edu.cpsc488.brainfeed.feed.FeedBoost;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static edu.cpsc488.brainfeed.mastery.MasteryTestData.answer;
import static edu.cpsc488.brainfeed.mastery.MasteryTestData.quizVideo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

// MasteryRepository.feedBoosts against a real Postgres: what it reads, and that it reads it as of
// the moment the feed started, so the pages of one visit don't move.
class FeedBoostsRepositoryTest {

    MasteryRepository repository;
    long me;
    int algebra;

    @BeforeEach
    void setUp() {
        TestDatabase.reset();
        repository = new MasteryRepository(TestDatabase.get());
        me = TestDatabase.addUser("testuser");
        algebra = TestDatabase.topicId("Algebra 2");
        quizVideo("video000001", "Algebra 2");
        quizVideo("video000002", "Algebra 2");
    }

    static Instant now() {
        return MasteryRepositoryTest.now();
    }

    @Test
    void nothingAnsweredIsNoBoosts() {
        assertTrue(repository.feedBoosts(me, now()).isEmpty());
    }

    @Test
    void halfwayToTheCheckpointBringsTheTopicForward() {
        answer(me, "video000001", 0, true, 30);
        answer(me, "video000001", 1, true, 29);
        assertEquals(List.of(new FeedBoost(algebra, "Toward level 2", false, 1)), repository.feedBoosts(me, now()));
    }

    @Test
    void allTheRightAnswersInOneVideoBringsNewVideosForward() {
        answer(me, "video000001", 0, true, 30);
        answer(me, "video000001", 1, true, 29);
        answer(me, "video000001", 2, true, 28);
        assertEquals(List.of(new FeedBoost(algebra, "Toward level 2", true, FeedBoosts.NEW_VIDEOS_WEIGHT)),
                repository.feedBoosts(me, now()));
    }

    @Test
    void answersAfterAsOfDontCount() {
        answer(me, "video000001", 0, true, 30);
        answer(me, "video000001", 1, true, 29);
        // the feed started 45 minutes ago, before either answer
        assertTrue(repository.feedBoosts(me, now().minus(Duration.ofMinutes(45))).isEmpty());
        // and 29.5 minutes ago only the first counted: less than halfway
        assertTrue(repository.feedBoosts(me, now().minus(Duration.ofSeconds(29 * 60 + 30))).isEmpty());
    }

    @Test
    void aLevelReachedAfterAsOfCountsAsTheOneBefore() {
        // level 2 reached a day ago with a pass, 3 right answers since (6 needed: halfway to level 3)
        TestDatabase.exec("""
                INSERT INTO mastery_checkpoints (user_id, topic_id, from_level, started_at, expires_at, finished_at, result)
                VALUES (?, ?, 1, now() - interval '25 hours', now() - interval '24 hours', now() - interval '24 hours', 'passed')
                """, me, algebra);
        answer(me, "video000001", 0, true, 120);
        answer(me, "video000001", 1, true, 110);
        answer(me, "video000002", 0, true, 100);
        // then level 3 was reached a minute ago, after the feed started
        TestDatabase.exec("INSERT INTO topic_mastery (user_id, topic_id, level, level_reached_at) VALUES (?, ?, 3, now() - interval '1 minute')",
                me, algebra);

        Instant feedStarted = now().minus(Duration.ofMinutes(10));
        assertEquals(List.of(new FeedBoost(algebra, "Toward level 3", false, 1)), repository.feedBoosts(me, feedStarted));
        // now: level 3 with nothing since, so nothing
        assertTrue(repository.feedBoosts(me, now()).isEmpty());
    }

    @Test
    void aPlacementPassedAfterAsOfIsntCountedYet() {
        TestDatabase.exec("INSERT INTO topic_mastery (user_id, topic_id, level, level_reached_at) VALUES (?, ?, 2, now())", me, algebra);
        answer(me, "video000001", 0, true, 30);
        answer(me, "video000001", 1, true, 29);
        // before the pass it was level 1 with 2 of 3 right answers
        assertEquals(List.of(new FeedBoost(algebra, "Toward level 2", false, 1)),
                repository.feedBoosts(me, now().minus(Duration.ofMinutes(5))));
    }

    @Test
    void aTopicQuietForThreeWeeksIsPractice() {
        answer(me, "video000001", 0, true, 30 * 24 * 60);
        assertEquals(List.of(new FeedBoost(algebra, "Practice: Algebra 2", false, 1)), repository.feedBoosts(me, now()));
    }

    @Test
    void onlyMyOwnAnswersCount() {
        long someoneElse = TestDatabase.addUser("otheruser");
        answer(someoneElse, "video000001", 0, true, 30);
        answer(someoneElse, "video000001", 1, true, 29);
        assertTrue(repository.feedBoosts(me, now()).isEmpty());
        assertEquals(1, repository.feedBoosts(someoneElse, now()).size());
    }
}
