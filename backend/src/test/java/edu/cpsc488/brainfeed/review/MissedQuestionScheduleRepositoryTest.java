package edu.cpsc488.brainfeed.review;

import edu.cpsc488.brainfeed.db.TestDatabase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static edu.cpsc488.brainfeed.review.MissedQuestionRepositoryTest.OTHER_VIDEO;
import static edu.cpsc488.brainfeed.review.MissedQuestionRepositoryTest.VIDEO;
import static edu.cpsc488.brainfeed.review.MissedQuestionRepositoryTest.addQuizVideo;
import static edu.cpsc488.brainfeed.review.MissedQuestionRepositoryTest.miss;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// Spaced review against a real Postgres: which misses are due, in what order, how wrong retries
// push them back, and that the schedule goes away with the user, the quiz or a right retry.
class MissedQuestionScheduleRepositoryTest {

    MissedQuestionRepository repository;
    long me;

    @BeforeEach
    void setUp() {
        TestDatabase.reset();
        repository = new MissedQuestionRepository(TestDatabase.get());
        me = TestDatabase.addUser("testuser");
        addQuizVideo(VIDEO, "Math");
    }

    static long scheduled() {
        return TestDatabase.number("SELECT count(*) FROM missed_question_schedule");
    }

    long misses(String youtubeId, int question) {
        return TestDatabase.number("SELECT misses FROM missed_question_schedule WHERE user_id = ? AND youtube_id = ? AND question_index = ?",
                me, youtubeId, question);
    }

    long gapDays(String youtubeId, int question) {
        return TestDatabase.number("""
                SELECT round(extract(epoch FROM due_at - updated_at) / 86400)::bigint FROM missed_question_schedule
                WHERE user_id = ? AND youtube_id = ? AND question_index = ?
                """, me, youtubeId, question);
    }

    // Moves every schedule row this many days into the past, as if that much time went by.
    static void daysPass(int days) {
        TestDatabase.exec("UPDATE missed_question_schedule SET due_at = due_at - make_interval(days => ?), "
                + "updated_at = updated_at - make_interval(days => ?)", days, days);
    }

    List<String> dueKeys(long userId, int limit) {
        return repository.due(userId, limit).stream().map(q -> q.youtubeId() + ":" + q.questionIndex()).toList();
    }

    @Test
    void aFreshMissIsNotDueForTenMinutes() {
        miss(me, VIDEO, 0, 5);
        assertTrue(repository.due(me, 5).isEmpty());

        miss(me, VIDEO, 1, 11);
        List<MissedQuestionRepository.DueQuestion> due = repository.due(me, 5);
        assertEquals(1, due.size());
        MissedQuestionRepository.DueQuestion question = due.get(0);
        assertEquals(VIDEO, question.youtubeId());
        assertEquals("Video " + VIDEO, question.videoTitle());
        assertEquals("Test Channel", question.creator());
        assertEquals(1, question.questionIndex());
        assertEquals("Where does it happen?", question.question());
        assertEquals(List.of("Leaves", "Roots", "Seeds", "Soil"), question.options());
        assertEquals(2, question.yourChoice());
        assertEquals(0, question.misses());
    }

    @Test
    void onlyMyOwnUnclearedMissesAreDue() {
        long someoneElse = TestDatabase.addUser("otheruser");
        miss(me, VIDEO, 0, 30);
        miss(someoneElse, VIDEO, 1, 30);
        // right first answers and cleared misses are never due
        MissedQuestionRepositoryTest.answer(me, VIDEO, 2, 3, true, 30);
        miss(someoneElse, VIDEO, 0, 30);
        assertTrue(repository.retry(someoneElse, VIDEO, 0, 1).orElseThrow().cleared());

        assertEquals(List.of(VIDEO + ":0"), dueKeys(me, 5));
        assertEquals(List.of(VIDEO + ":1"), dueKeys(someoneElse, 5));
    }

    @Test
    void wrongRetriesPushItBackOneThreeThenSevenDays() {
        miss(me, VIDEO, 0, 30);
        int[] expectedDays = {1, 3, 7, 7};
        for (int i = 0; i < expectedDays.length; i++) {
            Instant before = Instant.now();
            MissedQuestionRepository.Retry retry = repository.retry(me, VIDEO, 0, 3).orElseThrow();
            assertFalse(retry.correct());
            assertFalse(retry.cleared());
            assertEquals(i + 1, misses(VIDEO, 0));
            assertEquals(expectedDays[i], gapDays(VIDEO, 0));
            Duration away = Duration.between(before, retry.dueAt());
            assertTrue(away.compareTo(Duration.ofDays(expectedDays[i]).minusMinutes(1)) > 0, away.toString());
            assertTrue(away.compareTo(Duration.ofDays(expectedDays[i]).plusMinutes(1)) < 0, away.toString());
            // not due again until the gap has gone by
            assertTrue(repository.due(me, 5).isEmpty());
            daysPass(expectedDays[i]);
            assertEquals(List.of(VIDEO + ":0"), dueKeys(me, 5));
            assertEquals(i + 1, repository.due(me, 5).get(0).misses());
        }
    }

    @Test
    void retryingWorksWhetherOrNotItIsDue() {
        // the Review tab can retry anything on the list; it just shares the schedule
        miss(me, VIDEO, 0, 1);
        repository.retry(me, VIDEO, 0, 3);
        repository.retry(me, VIDEO, 0, 3);
        assertEquals(2, misses(VIDEO, 0));
        assertEquals(3, gapDays(VIDEO, 0));
        assertEquals(1, repository.list(me).total());
    }

    MissedQuestionRepository.Question listed(String youtubeId, int question) {
        return repository.list(me).topics().stream().flatMap(t -> t.questions().stream())
                .filter(q -> q.youtubeId().equals(youtubeId) && q.questionIndex() == question)
                .findFirst().orElseThrow();
    }

    @Test
    void theListSaysWhenEachQuestionIsDueByTheSameRulesAsTheFeed() {
        addQuizVideo(OTHER_VIDEO, "Math");
        miss(me, VIDEO, 0, 5);
        miss(me, VIDEO, 1, 30);
        miss(me, OTHER_VIDEO, 0, 30);
        repository.retry(me, OTHER_VIDEO, 0, 3);

        MissedQuestionRepository.MissedQuestions list = repository.list(me);
        assertEquals(3, list.total());
        assertEquals(1, list.due());

        // a fresh miss is due 10 minutes after it was made
        MissedQuestionRepository.Question fresh = listed(VIDEO, 0);
        assertFalse(fresh.due());
        assertEquals(ReviewSchedule.FIRST_REVIEW_AFTER, Duration.between(fresh.missedAt(), fresh.dueAt()));
        // an older one is due now
        MissedQuestionRepository.Question old = listed(VIDEO, 1);
        assertTrue(old.due());
        assertEquals(ReviewSchedule.FIRST_REVIEW_AFTER, Duration.between(old.missedAt(), old.dueAt()));
        // a wrong retry pushed this one back a day, exactly where the schedule says
        MissedQuestionRepository.Question pushed = listed(OTHER_VIDEO, 0);
        assertFalse(pushed.due());
        assertEquals(TestDatabase.number("SELECT floor(extract(epoch FROM due_at))::bigint FROM missed_question_schedule"),
                pushed.dueAt().getEpochSecond());

        // the list's "due" ones are exactly the feed's due list
        List<String> dueInList = repository.list(me).topics().stream().flatMap(t -> t.questions().stream())
                .filter(MissedQuestionRepository.Question::due)
                .map(q -> q.youtubeId() + ":" + q.questionIndex()).toList();
        assertEquals(dueKeys(me, 20), dueInList);

        daysPass(1);
        assertTrue(listed(OTHER_VIDEO, 0).due());
        assertEquals(2, repository.list(me).due());
    }

    @Test
    void theCountStopsAtTheCap() {
        miss(me, VIDEO, 0, 30);
        repository.retry(me, VIDEO, 0, 3);
        TestDatabase.exec("UPDATE missed_question_schedule SET misses = ?", ReviewSchedule.MAX_MISSES);
        repository.retry(me, VIDEO, 0, 3);
        assertEquals(ReviewSchedule.MAX_MISSES, misses(VIDEO, 0));
        assertEquals(7, gapDays(VIDEO, 0));
    }

    @Test
    void aRightRetryClearsItAndDropsTheSchedule() {
        miss(me, VIDEO, 0, 30);
        repository.retry(me, VIDEO, 0, 3);
        daysPass(1);
        MissedQuestionRepository.Retry retry = repository.retry(me, VIDEO, 0, 1).orElseThrow();
        assertTrue(retry.cleared());
        assertNull(retry.dueAt());
        assertEquals(0, scheduled());
        assertTrue(repository.due(me, 5).isEmpty());
        // nothing left to push back either
        assertTrue(repository.retry(me, VIDEO, 0, 3).isEmpty());
        assertEquals(0, scheduled());
    }

    @Test
    void aRetryOffTheListSchedulesNothing() {
        long someoneElse = TestDatabase.addUser("otheruser");
        miss(someoneElse, VIDEO, 0, 30);
        MissedQuestionRepositoryTest.answer(me, VIDEO, 1, 0, true, 30);
        assertTrue(repository.retry(me, VIDEO, 0, 3).isEmpty());
        assertTrue(repository.retry(me, VIDEO, 1, 3).isEmpty());
        assertTrue(repository.retry(me, "video000009", 0, 3).isEmpty());
        assertEquals(0, scheduled());
    }

    @Test
    void oldestDueComesFirstButOnePerVideoBeforeASecond() {
        addQuizVideo(OTHER_VIDEO, "Math");
        addQuizVideo("video000003", "Algebra 2");
        miss(me, VIDEO, 0, 60);
        miss(me, VIDEO, 1, 50);
        miss(me, VIDEO, 2, 40);
        miss(me, OTHER_VIDEO, 0, 30);
        miss(me, "video000003", 1, 20);

        assertEquals(List.of(VIDEO + ":0", OTHER_VIDEO + ":0", "video000003:1", VIDEO + ":1", VIDEO + ":2"),
                dueKeys(me, 10));
        assertEquals(List.of(VIDEO + ":0", OTHER_VIDEO + ":0"), dueKeys(me, 2));
    }

    @Test
    void aPushedBackQuestionWaitsBehindOlderOnes() {
        addQuizVideo(OTHER_VIDEO, "Math");
        miss(me, VIDEO, 0, 60 * 24 * 3);
        miss(me, OTHER_VIDEO, 0, 60);
        repository.retry(me, VIDEO, 0, 3);
        assertEquals(List.of(OTHER_VIDEO + ":0"), dueKeys(me, 5));
        // a day later it's due again, but its due time is newer than the other miss's
        daysPass(1);
        assertEquals(List.of(OTHER_VIDEO + ":0", VIDEO + ":0"), dueKeys(me, 5));
    }

    @Test
    void deletedAndBrokenQuizzesAreNeverDue() {
        addQuizVideo(OTHER_VIDEO, "Math");
        String broken = "video000003";
        TestDatabase.addVideo(broken, TestDatabase.topicId("Math"));
        TestDatabase.exec("INSERT INTO video_study (youtube_id, summary, questions, model) VALUES (?, 'Broken.', CAST(? AS jsonb), 'test')",
                broken, "[{\"question\":\"No options\"}]");
        miss(me, VIDEO, 0, 30);
        miss(me, OTHER_VIDEO, 0, 30);
        miss(me, broken, 0, 30);
        miss(me, broken, 3, 30);
        TestDatabase.exec("DELETE FROM videos WHERE youtube_id = ?", VIDEO);
        TestDatabase.exec("DELETE FROM video_study WHERE youtube_id = ?", OTHER_VIDEO);

        assertTrue(repository.due(me, 5).isEmpty());
    }

    @Test
    void theScheduleGoesWithTheUserAndTheQuiz() {
        long someoneElse = TestDatabase.addUser("otheruser");
        addQuizVideo(OTHER_VIDEO, "Math");
        miss(me, VIDEO, 0, 30);
        miss(me, OTHER_VIDEO, 0, 30);
        miss(someoneElse, OTHER_VIDEO, 1, 30);
        repository.retry(me, VIDEO, 0, 3);
        repository.retry(me, OTHER_VIDEO, 0, 3);
        repository.retry(someoneElse, OTHER_VIDEO, 1, 3);
        assertEquals(3, scheduled());

        // a rewritten quiz takes its rows; banning the video takes the rest of that video's
        TestDatabase.exec("DELETE FROM video_study WHERE youtube_id = ?", VIDEO);
        assertEquals(2, scheduled());
        TestDatabase.exec("DELETE FROM users WHERE id = ?", someoneElse);
        assertEquals(1, scheduled());
        TestDatabase.exec("DELETE FROM videos WHERE youtube_id = ?", OTHER_VIDEO);
        assertEquals(0, scheduled());
    }

    @Test
    void theDatabaseRefusesBadScheduleRows() {
        String insert = """
                INSERT INTO missed_question_schedule (user_id, youtube_id, question_index, misses, due_at)
                VALUES (?, ?, ?, ?, now() + make_interval(days => ?))
                """;
        assertThrows(RuntimeException.class, () -> TestDatabase.exec(insert, me, VIDEO, 5, 1, 1));
        assertThrows(RuntimeException.class, () -> TestDatabase.exec(insert, me, VIDEO, -1, 1, 1));
        assertThrows(RuntimeException.class, () -> TestDatabase.exec(insert, me, VIDEO, 0, 0, 1));
        assertThrows(RuntimeException.class, () -> TestDatabase.exec(insert, me, VIDEO, 0, 1001, 1));
        // the gap has to be 1 to 7 days
        assertThrows(RuntimeException.class, () -> TestDatabase.exec(insert, me, VIDEO, 0, 1, 0));
        assertThrows(RuntimeException.class, () -> TestDatabase.exec(insert, me, VIDEO, 0, 1, 8));
        // no quiz for this video, and no such user
        assertThrows(RuntimeException.class, () -> TestDatabase.exec(insert, me, "video000009", 0, 1, 1));
        assertThrows(RuntimeException.class, () -> TestDatabase.exec(insert, me + 1000, VIDEO, 0, 1, 1));
        TestDatabase.exec(insert, me, VIDEO, 0, 1, 1);
        assertThrows(RuntimeException.class, () -> TestDatabase.exec(insert, me, VIDEO, 0, 2, 3));
        assertEquals(1, scheduled());
    }

    @Test
    void twentyWrongRetriesAtOnceEachCountOnce() throws Exception {
        miss(me, VIDEO, 0, 30);
        ExecutorService pool = Executors.newFixedThreadPool(20);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<Boolean>> sent = new ArrayList<>();
            for (int i = 0; i < 20; i++) {
                sent.add(pool.submit(() -> {
                    start.await();
                    return repository.retry(me, VIDEO, 0, 3).isPresent();
                }));
            }
            start.countDown();
            for (Future<Boolean> result : sent) {
                assertTrue(result.get());
            }
        } finally {
            pool.shutdown();
        }
        assertEquals(1, scheduled());
        assertEquals(20, misses(VIDEO, 0));
        assertEquals(7, gapDays(VIDEO, 0));
    }

    @Test
    void retriesNeverTouchScores() {
        miss(me, VIDEO, 0, 30);
        MissedQuestionRepositoryTest.answer(me, VIDEO, 1, 0, true, 20);
        String before = MissedQuestionRepositoryTest.scores();
        repository.retry(me, VIDEO, 0, 3);
        repository.retry(me, VIDEO, 0, 2);
        repository.due(me, 5);
        assertEquals(before, MissedQuestionRepositoryTest.scores());
    }
}
