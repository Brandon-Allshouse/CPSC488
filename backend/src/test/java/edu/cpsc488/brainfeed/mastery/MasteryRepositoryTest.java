package edu.cpsc488.brainfeed.mastery;

import edu.cpsc488.brainfeed.db.TestDatabase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static edu.cpsc488.brainfeed.mastery.MasteryTestData.ANSWER_BY_QUESTION;
import static edu.cpsc488.brainfeed.mastery.MasteryTestData.WRONG;
import static edu.cpsc488.brainfeed.mastery.MasteryTestData.answer;
import static edu.cpsc488.brainfeed.mastery.MasteryTestData.quizVideo;
import static edu.cpsc488.brainfeed.mastery.MasteryTestData.readyForLevelTwo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// Levels and checkpoints against a real Postgres: what counts toward a level, which questions a
// checkpoint gets, grading, the wait after a fail, one open checkpoint, ids that aren't yours,
// dropped questions, cascades, CHECKs and parallel requests.
class MasteryRepositoryTest {

    MasteryRepository repository;
    long me;
    int algebra;

    @BeforeEach
    void setUp() {
        TestDatabase.reset();
        repository = new MasteryRepository(TestDatabase.get());
        me = TestDatabase.addUser("testuser");
        algebra = TestDatabase.topicId("Algebra 2");
    }

    // Postgres keeps microseconds, so the test's times are cut to that too and compare equal.
    static Instant now() {
        return Instant.now().truncatedTo(ChronoUnit.MICROS);
    }

    private TopicProgress topic(long userId, int topicId) {
        return repository.overview(userId, now()).topics().stream()
                .filter(t -> t.topicId() == topicId).findFirst().orElse(null);
    }

    private MasteryRepository.Checkpoint start() {
        MasteryRepository.Start start = repository.start(me, algebra, now());
        assertNull(start.refusal(), start.message());
        return start.checkpoint();
    }

    /** Answers every question, getting {@code wrong} of them wrong. Returns the last answer. */
    private MasteryRepository.Answered finish(MasteryRepository.Checkpoint checkpoint, int wrong) {
        MasteryRepository.Answered last = null;
        int missed = 0;
        for (MasteryRepository.Question q : checkpoint.questions()) {
            boolean miss = missed++ < wrong;
            last = repository.answer(me, checkpoint.id(), q.position(),
                    miss ? WRONG : ANSWER_BY_QUESTION.get(q.question()), now());
        }
        return last;
    }

    @Test
    void nobodyWithoutRightAnswersHasNoTopics() {
        quizVideo("video000001", "Algebra 2");
        answer(me, "video000001", 0, false, 5);
        assertTrue(repository.overview(me, now()).topics().isEmpty());
        assertEquals(MasteryRepository.Refusal.NOT_FOUND, repository.start(me, algebra, now()).refusal());
    }

    @Test
    void theFirstRightAnswerIsLevelOneAndCountsTowardTheCheckpoint() {
        quizVideo("video000001", "Algebra 2");
        answer(me, "video000001", 0, false, 6);
        answer(me, "video000001", 1, true, 5);
        answer(me, "video000001", 2, true, 4);

        TopicProgress progress = topic(me, algebra);
        assertEquals(1, progress.level());
        assertEquals(2, progress.rightAnswers());
        assertEquals(1, progress.videos());
        assertEquals("locked", progress.status());
        assertEquals("Math", progress.subject());
    }

    @Test
    void onlyMyOwnAnswersCount() {
        long someoneElse = TestDatabase.addUser("otheruser");
        readyForLevelTwo(someoneElse);
        assertTrue(repository.overview(me, now()).topics().isEmpty());
        assertEquals("ready", topic(someoneElse, algebra).status());
    }

    @Test
    void enoughRightAnswersAcrossTwoVideosUnlockTheCheckpoint() {
        readyForLevelTwo(me);
        assertEquals("ready", topic(me, algebra).status());
    }

    @Test
    void questionsComeOnlyFromVideosIAnsweredWithMissesFirst() {
        readyForLevelTwo(me);
        answer(me, "video000002", 2, false, 27);
        // a quiz in the same topic I never answered, and one in another topic
        quizVideo("video000003", "Algebra 2");
        quizVideo("video000004", "Calculus");
        answer(me, "video000004", 0, true, 1);

        MasteryRepository.Checkpoint checkpoint = start();
        assertEquals(5, checkpoint.questions().size());
        Set<String> videos = new HashSet<>();
        checkpoint.questions().forEach(q -> videos.add(q.youtubeId()));
        assertEquals(Set.of("video000001", "video000002"), videos);
        // the miss leads
        assertEquals("video000002", checkpoint.questions().get(0).youtubeId());
        assertEquals("What gas comes out?", checkpoint.questions().get(0).question());
        assertEquals("Video video000002", checkpoint.questions().get(0).videoTitle());
        // nothing answered yet, so no answers are in it
        checkpoint.questions().forEach(q -> assertNull(q.answer()));
        assertEquals(1, checkpoint.fromLevel());
        assertEquals("Algebra 2", checkpoint.topic());
    }

    @Test
    void passingRaisesTheLevelAndStartsTheCountAgain() {
        readyForLevelTwo(me);
        MasteryRepository.Answered last = finish(start(), 1);
        assertEquals(MasteryRepository.Outcome.PASSED, last.outcome());
        assertEquals(2, last.level());
        assertEquals(new MasteryRepository.Progress(5, 5, 4), last.progress());

        TopicProgress progress = topic(me, algebra);
        assertEquals(2, progress.level());
        assertEquals(0, progress.rightAnswers());
        assertEquals(6, progress.rightNeeded());
        assertEquals(3, progress.videosNeeded());
        assertEquals("locked", progress.status());
        assertNull(repository.overview(me, now()).open());
        assertEquals("passed", TestDatabase.text("SELECT result FROM mastery_checkpoints"));
    }

    @Test
    void checkpointAnswersNeverTouchScores() {
        readyForLevelTwo(me);
        long attempts = TestDatabase.number("SELECT count(*) FROM quiz_attempts");
        long points = TestDatabase.number("SELECT sum(points) FROM quiz_attempts");
        finish(start(), 0);
        assertEquals(attempts, TestDatabase.number("SELECT count(*) FROM quiz_attempts"));
        assertEquals(points, TestDatabase.number("SELECT sum(points) FROM quiz_attempts"));
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM quiz_streaks"));
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM missed_question_clears"));
    }

    @Test
    void twoWrongFailsKeepsTheLevelAndWaitsAnHour() {
        readyForLevelTwo(me);
        MasteryRepository.Answered last = finish(start(), 2);
        assertEquals(MasteryRepository.Outcome.FAILED, last.outcome());
        assertEquals(1, last.level());

        TopicProgress progress = topic(me, algebra);
        assertEquals(1, progress.level());
        assertEquals("cooldown", progress.status());
        // the count toward the checkpoint is where it was
        assertEquals(3, progress.rightAnswers());
        MasteryRepository.Start again = repository.start(me, algebra, now());
        assertEquals(MasteryRepository.Refusal.NOT_NOW, again.refusal());
        assertTrue(again.message().startsWith("You can try the level 2 checkpoint again in"), again.message());

        // an hour later it can be taken again
        assertNull(repository.start(me, algebra, now().plus(Duration.ofMinutes(61))).refusal());
    }

    @Test
    void startingAgainResumesTheOpenCheckpointWithItsAnswers() {
        readyForLevelTwo(me);
        MasteryRepository.Checkpoint first = start();
        MasteryRepository.Question q = first.questions().get(0);
        repository.answer(me, first.id(), q.position(), ANSWER_BY_QUESTION.get(q.question()), now());

        MasteryRepository.Start again = repository.start(me, algebra, now());
        assertTrue(again.resumed());
        assertEquals(first.id(), again.checkpoint().id());
        MasteryRepository.Answer answer = again.checkpoint().questions().get(0).answer();
        assertNotNull(answer);
        assertTrue(answer.correct());
        assertNull(again.checkpoint().questions().get(1).answer());
        assertEquals(1, TestDatabase.number("SELECT count(*) FROM mastery_checkpoints"));
    }

    @Test
    void onlyOneCheckpointIsOpenAtATime() {
        readyForLevelTwo(me);
        quizVideo("video000005", "Calculus");
        quizVideo("video000006", "Calculus");
        answer(me, "video000005", 0, true, 3);
        answer(me, "video000005", 1, true, 2);
        answer(me, "video000006", 0, true, 1);
        start();

        MasteryRepository.Start other = repository.start(me, TestDatabase.topicId("Calculus"), now());
        assertEquals(MasteryRepository.Refusal.NOT_NOW, other.refusal());
        assertTrue(other.message().startsWith("Finish your Algebra 2 checkpoint first."), other.message());
        assertEquals("open", topic(me, algebra).status());
        assertEquals(algebra, repository.overview(me, now()).open().topicId());
    }

    @Test
    void theDatabaseRefusesASecondOpenCheckpoint() {
        readyForLevelTwo(me);
        start();
        assertThrows(RuntimeException.class, () -> TestDatabase.exec("""
                INSERT INTO mastery_checkpoints (user_id, topic_id, from_level, expires_at)
                VALUES (?, ?, 1, now() + interval '30 minutes')
                """, me, algebra));
    }

    @Test
    void parallelStartsOpenOneCheckpoint() throws Exception {
        readyForLevelTwo(me);
        int requests = 20;
        ExecutorService pool = Executors.newFixedThreadPool(requests);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<MasteryRepository.Start>> results = new ArrayList<>();
        for (int i = 0; i < requests; i++) {
            results.add(pool.submit(() -> {
                go.await();
                return repository.start(me, algebra, now());
            }));
        }
        go.countDown();
        Set<Long> ids = new HashSet<>();
        int resumed = 0;
        for (Future<MasteryRepository.Start> result : results) {
            MasteryRepository.Start start = result.get();
            ids.add(start.checkpoint().id());
            resumed += start.resumed() ? 1 : 0;
        }
        pool.shutdown();
        assertEquals(1, ids.size());
        assertEquals(requests - 1, resumed);
        assertEquals(1, TestDatabase.number("SELECT count(*) FROM mastery_checkpoints"));
    }

    @Test
    void parallelAnswersToOneQuestionCountOnce() throws Exception {
        readyForLevelTwo(me);
        MasteryRepository.Checkpoint checkpoint = start();
        MasteryRepository.Question q = checkpoint.questions().get(0);
        int requests = 20;
        ExecutorService pool = Executors.newFixedThreadPool(requests);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<MasteryRepository.Answered>> results = new ArrayList<>();
        for (int i = 0; i < requests; i++) {
            int choice = i % 4;
            results.add(pool.submit(() -> {
                go.await();
                return repository.answer(me, checkpoint.id(), q.position(), choice, now());
            }));
        }
        go.countDown();
        int taken = 0;
        for (Future<MasteryRepository.Answered> result : results) {
            MasteryRepository.Answered answered = result.get();
            if (answered.refusal() == null) {
                taken++;
            } else {
                assertEquals(MasteryRepository.AnswerRefusal.ALREADY_ANSWERED, answered.refusal());
            }
        }
        pool.shutdown();
        assertEquals(1, taken);
        assertEquals(1, TestDatabase.number("SELECT count(choice) FROM mastery_checkpoint_questions"));
    }

    @Test
    void aQuestionCanOnlyBeAnsweredOnce() {
        readyForLevelTwo(me);
        MasteryRepository.Checkpoint checkpoint = start();
        repository.answer(me, checkpoint.id(), 0, WRONG, now());
        assertEquals(MasteryRepository.AnswerRefusal.ALREADY_ANSWERED,
                repository.answer(me, checkpoint.id(), 0, 1, now()).refusal());
    }

    @Test
    void someoneElsesCheckpointIsNotOpenForMe() {
        readyForLevelTwo(me);
        MasteryRepository.Checkpoint mine = start();
        long someoneElse = TestDatabase.addUser("otheruser");
        assertEquals(MasteryRepository.AnswerRefusal.NOT_OPEN,
                repository.answer(someoneElse, mine.id(), 0, 1, now()).refusal());
        assertEquals(MasteryRepository.AnswerRefusal.NOT_OPEN,
                repository.answer(me, mine.id() + 1000, 0, 1, now()).refusal());
        // nothing of mine changed
        assertEquals(0, TestDatabase.number("SELECT count(choice) FROM mastery_checkpoint_questions"));
    }

    @Test
    void aFinishedCheckpointTakesNoMoreAnswers() {
        readyForLevelTwo(me);
        MasteryRepository.Checkpoint checkpoint = start();
        finish(checkpoint, 0);
        assertEquals(MasteryRepository.AnswerRefusal.NOT_OPEN,
                repository.answer(me, checkpoint.id(), 0, 1, now()).refusal());
    }

    @Test
    void runningOutOfTimeGradesWhatWasAnswered() {
        readyForLevelTwo(me);
        MasteryRepository.Checkpoint checkpoint = start();
        // two right, then the time runs out: three unanswered count as wrong
        for (MasteryRepository.Question q : checkpoint.questions().subList(0, 2)) {
            repository.answer(me, checkpoint.id(), q.position(), ANSWER_BY_QUESTION.get(q.question()), now());
        }
        Instant later = now().plus(Duration.ofMinutes(31));
        assertEquals(MasteryRepository.AnswerRefusal.NOT_OPEN,
                repository.answer(me, checkpoint.id(), 2, 1, later).refusal());
        assertEquals("failed", TestDatabase.text("SELECT result FROM mastery_checkpoints"));
        // the wait counts from when the time ran out
        TopicProgress progress = repository.overview(me, later).topics().get(0);
        assertEquals("cooldown", progress.status());
        assertEquals(checkpoint.expiresAt().plus(Duration.ofHours(1)), progress.retryAt());
    }

    @Test
    void anUntouchedCheckpointJustCloses() {
        readyForLevelTwo(me);
        start();
        Instant later = now().plus(Duration.ofMinutes(31));
        MasteryRepository.Overview overview = repository.overview(me, later);
        assertNull(overview.open());
        assertEquals("ready", overview.topics().get(0).status());
        assertEquals("expired", TestDatabase.text("SELECT result FROM mastery_checkpoints"));
    }

    @Test
    void aRewrittenQuizDropsItsQuestionsAndTheRestAreGraded() {
        readyForLevelTwo(me);
        MasteryRepository.Checkpoint checkpoint = start();
        // an admin rewrites video000002's quiz mid-checkpoint
        TestDatabase.exec("DELETE FROM video_study WHERE youtube_id = 'video000002'");
        List<MasteryRepository.Question> left = checkpoint.questions().stream()
                .filter(q -> q.youtubeId().equals("video000001")).toList();
        MasteryRepository.Question gone = checkpoint.questions().stream()
                .filter(q -> q.youtubeId().equals("video000002")).findFirst().orElseThrow();

        MasteryRepository.Answered dropped = repository.answer(me, checkpoint.id(), gone.position(), 1, now());
        assertTrue(dropped.dropped());
        assertNull(dropped.answer());
        assertNull(dropped.outcome());
        assertEquals(left.size(), dropped.progress().total());

        MasteryRepository.Answered last = null;
        for (MasteryRepository.Question q : left) {
            last = repository.answer(me, checkpoint.id(), q.position(), ANSWER_BY_QUESTION.get(q.question()), now());
        }
        assertEquals(MasteryRepository.Outcome.PASSED, last.outcome());
        assertEquals(2, topic(me, algebra).level());
    }

    @Test
    void everyQuestionDroppedEndsWithNoResult() {
        readyForLevelTwo(me);
        MasteryRepository.Checkpoint checkpoint = start();
        // banning both videos deletes their quizzes
        TestDatabase.exec("DELETE FROM videos");
        MasteryRepository.Answered answered = repository.answer(me, checkpoint.id(), 0, 1, now());
        assertTrue(answered.dropped());
        assertEquals(MasteryRepository.Outcome.VOID, answered.outcome());
        assertEquals("void", TestDatabase.text("SELECT result FROM mastery_checkpoints"));
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM topic_mastery"));
    }

    @Test
    void tooFewQuestionsIsRefusedWithWhatToDo() {
        quizVideo("video000001", "Algebra 2");
        quizVideo("video000002", "Algebra 2");
        answer(me, "video000001", 0, true, 5);
        answer(me, "video000001", 1, true, 4);
        answer(me, "video000002", 0, true, 3);
        // video000002's quiz shrinks to 1 question: 4 left between the two videos
        TestDatabase.exec("UPDATE video_study SET questions = jsonb_build_array(questions -> 0) WHERE youtube_id = 'video000002'");
        assertEquals("needs_videos", topic(me, algebra).status());
        MasteryRepository.Start start = repository.start(me, algebra, now());
        assertEquals(MasteryRepository.Refusal.NOT_NOW, start.refusal());
        assertEquals(TopicProgress.needsVideosHint("Algebra 2"), start.message());
    }

    @Test
    void lockedTopicsCantBeStarted() {
        quizVideo("video000001", "Algebra 2");
        answer(me, "video000001", 0, true, 5);
        MasteryRepository.Start start = repository.start(me, algebra, now());
        assertEquals(MasteryRepository.Refusal.NOT_NOW, start.refusal());
        assertTrue(start.message().contains("to unlock the level 2 checkpoint"), start.message());
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM mastery_checkpoints"));
    }

    @Test
    void tenStartsADayIsTheLimit() {
        readyForLevelTwo(me);
        for (int i = 0; i < MasteryRules.STARTS_PER_DAY; i++) {
            TestDatabase.exec("""
                    INSERT INTO mastery_checkpoints (user_id, topic_id, from_level, started_at, expires_at, finished_at, result)
                    VALUES (?, ?, 1, now() - interval '2 hours', now() - interval '90 minutes', now() - interval '90 minutes', 'expired')
                    """, me, algebra);
        }
        assertEquals(MasteryRepository.Refusal.DAILY_LIMIT, repository.start(me, algebra, now()).refusal());
        // a day later they've aged out
        assertNull(repository.start(me, algebra, now().plus(Duration.ofHours(23))).refusal());
    }

    @Test
    void levelFiveIsTheTop() {
        readyForLevelTwo(me);
        TestDatabase.exec("INSERT INTO topic_mastery (user_id, topic_id, level, level_reached_at) VALUES (?, ?, 5, now())",
                me, algebra);
        assertEquals("top", topic(me, algebra).status());
        assertEquals(MasteryRepository.Refusal.NOT_NOW, repository.start(me, algebra, now()).refusal());
    }

    @Test
    void storedLevelsStayWhenTheAnswersAreDetached() {
        readyForLevelTwo(me);
        finish(start(), 0);
        // both quizzes rewritten: the answers detach from their videos
        TestDatabase.exec("DELETE FROM video_study");
        TopicProgress progress = topic(me, algebra);
        assertEquals(2, progress.level());
        assertEquals(0, progress.videos());
    }

    @Test
    void deletingTheAccountDeletesEverything() {
        readyForLevelTwo(me);
        finish(start(), 0);
        // and one still open
        TestDatabase.exec("INSERT INTO mastery_checkpoints (user_id, topic_id, from_level, expires_at) VALUES (?, ?, 2, now() + interval '30 minutes')",
                me, algebra);
        TestDatabase.exec("DELETE FROM users WHERE id = ?", me);
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM topic_mastery"));
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM mastery_checkpoints"));
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM mastery_checkpoint_questions"));
    }

    @Test
    void removingATopicDeletesItsLevelsAndCheckpoints() {
        long someone = TestDatabase.addUser("otheruser");
        TestDatabase.exec("INSERT INTO topics (name, search_query, parent_id, source, created_by) VALUES ('Black Holes', 'black holes', ?, 'ai', ?)",
                TestDatabase.topicId("Physics"), someone);
        int holes = TestDatabase.topicId("Black Holes");
        TestDatabase.exec("INSERT INTO topic_mastery (user_id, topic_id, level, level_reached_at) VALUES (?, ?, 2, now())", me, holes);
        TestDatabase.exec("INSERT INTO mastery_checkpoints (user_id, topic_id, from_level, expires_at) VALUES (?, ?, 2, now() + interval '30 minutes')",
                me, holes);
        TestDatabase.exec("DELETE FROM topics WHERE id = ?", holes);
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM topic_mastery"));
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM mastery_checkpoints"));
    }

    @Test
    void checksRefuseBadRows() {
        assertThrows(RuntimeException.class, () -> TestDatabase.exec(
                "INSERT INTO topic_mastery (user_id, topic_id, level, level_reached_at) VALUES (?, ?, 6, now())", me, algebra));
        assertThrows(RuntimeException.class, () -> TestDatabase.exec(
                "INSERT INTO topic_mastery (user_id, topic_id, level, level_reached_at) VALUES (?, ?, 0, now())", me, algebra));
        assertThrows(RuntimeException.class, () -> TestDatabase.exec(
                "INSERT INTO mastery_checkpoints (user_id, topic_id, from_level, expires_at) VALUES (?, ?, 5, now() + interval '30 minutes')",
                me, algebra));
        // finished without a result
        assertThrows(RuntimeException.class, () -> TestDatabase.exec(
                "INSERT INTO mastery_checkpoints (user_id, topic_id, from_level, expires_at, finished_at) VALUES (?, ?, 1, now() + interval '30 minutes', now())",
                me, algebra));
        // open for a day
        assertThrows(RuntimeException.class, () -> TestDatabase.exec(
                "INSERT INTO mastery_checkpoints (user_id, topic_id, from_level, expires_at) VALUES (?, ?, 1, now() + interval '1 day')",
                me, algebra));
        long id = TestDatabase.number(
                "INSERT INTO mastery_checkpoints (user_id, topic_id, from_level, expires_at) VALUES (?, ?, 1, now() + interval '30 minutes') RETURNING id",
                me, algebra);
        quizVideo("video000001", "Algebra 2");
        // an answer without being marked right or wrong
        assertThrows(RuntimeException.class, () -> TestDatabase.exec(
                "INSERT INTO mastery_checkpoint_questions (checkpoint_id, position, youtube_id, question_index, choice) VALUES (?, 0, 'video000001', 0, 1)", id));
        assertThrows(RuntimeException.class, () -> TestDatabase.exec(
                "INSERT INTO mastery_checkpoint_questions (checkpoint_id, position, youtube_id, question_index) VALUES (?, 5, 'video000001', 0)", id));
        assertThrows(RuntimeException.class, () -> TestDatabase.exec(
                "INSERT INTO mastery_checkpoint_questions (checkpoint_id, position, youtube_id, question_index, choice, correct, answered_at) VALUES (?, 0, 'video000001', 0, 4, false, now())", id));
        assertFalse(TestDatabase.number("SELECT count(*) FROM mastery_checkpoint_questions") > 0);
    }
}
