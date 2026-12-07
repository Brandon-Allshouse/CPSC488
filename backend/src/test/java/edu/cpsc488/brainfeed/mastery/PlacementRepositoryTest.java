package edu.cpsc488.brainfeed.mastery;

import edu.cpsc488.brainfeed.db.TestDatabase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// Placements against a real Postgres: who gets offered one, which questions it draws, the jump to
// level 2 and no further, the day between tries, the shared limits, other people's topics and ids,
// parallel starts and the CHECKs.
class PlacementRepositoryTest {

    MasteryRepository repository;
    long me;
    int algebra;

    @BeforeEach
    void setUp() {
        TestDatabase.reset();
        repository = new MasteryRepository(TestDatabase.get(), new Random(4));
        me = TestDatabase.addUser("testuser");
        algebra = TestDatabase.topicId("Algebra 2");
    }

    static Instant now() {
        return MasteryRepositoryTest.now();
    }

    private void follow(long userId, String topic) {
        TestDatabase.exec("INSERT INTO user_interests (user_id, topic_id) VALUES (?, ?)", userId, TestDatabase.topicId(topic));
    }

    /** Three quiz videos in Algebra 2 (9 questions) that nobody has answered. */
    private void threeAlgebraQuizzes() {
        quizVideo("video000001", "Algebra 2");
        quizVideo("video000002", "Algebra 2");
        quizVideo("video000003", "Algebra 2");
    }

    private Placement placement(long userId, int topicId) {
        return repository.overview(userId, now()).placements().stream()
                .filter(p -> p.topicId() == topicId).findFirst().orElse(null);
    }

    private MasteryRepository.Checkpoint startPlacement() {
        MasteryRepository.Start start = repository.startPlacement(me, algebra, now());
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
    void aFollowedTopicWithThreeQuizzesIsOfferedAtLevelZero() {
        follow(me, "Algebra 2");
        threeAlgebraQuizzes();
        Placement offered = placement(me, algebra);
        assertEquals("ready", offered.status());
        assertEquals(0, offered.level());
        assertEquals("Math", offered.subject());
        // level 0, so it isn't in the levels list
        assertTrue(repository.overview(me, now()).topics().isEmpty());
    }

    @Test
    void topicsUnderAFollowedSubjectCountButOnlyOnesWithQuizzesAreListed() {
        follow(me, "Math");
        threeAlgebraQuizzes();
        List<Placement> placements = repository.overview(me, now()).placements();
        assertEquals(List.of(algebra), placements.stream().map(Placement::topicId).toList());
    }

    @Test
    void aPlacementIsFiveQuestionsFromAtLeastThreeVideosWithoutTheAnswers() {
        follow(me, "Algebra 2");
        threeAlgebraQuizzes();
        MasteryRepository.Checkpoint checkpoint = startPlacement();
        assertEquals("placement", checkpoint.kind());
        assertEquals(0, checkpoint.fromLevel());
        assertEquals(5, checkpoint.questions().size());
        Set<String> videos = new HashSet<>();
        checkpoint.questions().forEach(q -> videos.add(q.youtubeId()));
        assertEquals(3, videos.size());
        checkpoint.questions().forEach(q -> assertNull(q.answer()));
        assertEquals("placement", TestDatabase.text("SELECT kind FROM mastery_checkpoints"));
        assertEquals("open", placement(me, algebra).status());
    }

    @Test
    void passingGoesStraightToLevelTwoAndNeverScores() {
        follow(me, "Algebra 2");
        threeAlgebraQuizzes();
        MasteryRepository.Answered last = finish(startPlacement(), 1);
        assertEquals(MasteryRepository.Outcome.PASSED, last.outcome());
        assertEquals(2, last.level());
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM quiz_attempts"));
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM quiz_streaks"));

        TopicProgress progress = repository.overview(me, now()).topics().get(0);
        assertEquals(2, progress.level());
        assertEquals(0, progress.rightAnswers());
        // at level 2 there's nothing left to place out of
        assertNull(placement(me, algebra));
        MasteryRepository.Start again = repository.startPlacement(me, algebra, now().plus(Duration.ofDays(2)));
        assertEquals(MasteryRepository.Refusal.NOT_NOW, again.refusal());
        assertTrue(again.message().startsWith("You're already at level 2 in Algebra 2"), again.message());
    }

    @Test
    void passingFromLevelOneIsStillOnlyLevelTwo() {
        follow(me, "Algebra 2");
        threeAlgebraQuizzes();
        answer(me, "video000001", 0, true, 30);
        assertEquals(1, placement(me, algebra).level());
        MasteryRepository.Checkpoint checkpoint = startPlacement();
        assertEquals(1, checkpoint.fromLevel());
        assertEquals(2, finish(checkpoint, 0).level());
        assertEquals(2, TestDatabase.number("SELECT level FROM topic_mastery"));
    }

    @Test
    void failingKeepsTheTopicAsItWasAndWaitsADay() {
        follow(me, "Algebra 2");
        threeAlgebraQuizzes();
        MasteryRepository.Answered last = finish(startPlacement(), 2);
        assertEquals(MasteryRepository.Outcome.FAILED, last.outcome());
        assertEquals(0, last.level());
        // no level, and no hour's wait stored for the level checkpoint either
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM topic_mastery"));
        Placement waiting = placement(me, algebra);
        assertEquals("wait", waiting.status());
        MasteryRepository.Start again = repository.startPlacement(me, algebra, now());
        assertEquals(MasteryRepository.Refusal.NOT_NOW, again.refusal());
        assertTrue(again.message().startsWith("You can take another Algebra 2 placement in"), again.message());
        // a day later it can be taken again
        assertNull(repository.startPlacement(me, algebra, now().plus(Duration.ofHours(25))).refusal());
    }

    @Test
    void anUntouchedPlacementThatRanOutStillCountsForTheDay() {
        follow(me, "Algebra 2");
        threeAlgebraQuizzes();
        startPlacement();
        Instant later = now().plus(Duration.ofMinutes(31));
        assertEquals("wait", repository.overview(me, later).placements().get(0).status());
        assertEquals("expired", TestDatabase.text("SELECT result FROM mastery_checkpoints"));
        assertEquals(MasteryRepository.Refusal.NOT_NOW, repository.startPlacement(me, algebra, later).refusal());
    }

    @Test
    void startingAgainResumesTheOpenPlacement() {
        follow(me, "Algebra 2");
        threeAlgebraQuizzes();
        MasteryRepository.Checkpoint first = startPlacement();
        MasteryRepository.Start again = repository.startPlacement(me, algebra, now());
        assertTrue(again.resumed());
        assertEquals(first.id(), again.checkpoint().id());
        assertEquals(1, TestDatabase.number("SELECT count(*) FROM mastery_checkpoints"));
    }

    @Test
    void aTopicIDontFollowIsNotFound() {
        threeAlgebraQuizzes();
        follow(me, "Space");
        assertEquals(MasteryRepository.Refusal.NOT_FOUND, repository.startPlacement(me, algebra, now()).refusal());
        assertEquals(MasteryRepository.Refusal.NOT_FOUND, repository.startPlacement(me, 999999, now()).refusal());
        // someone else following it doesn't help
        follow(TestDatabase.addUser("otheruser"), "Algebra 2");
        assertEquals(MasteryRepository.Refusal.NOT_FOUND, repository.startPlacement(me, algebra, now()).refusal());
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM mastery_checkpoints"));
    }

    @Test
    void someoneElsesTopicWaitingForReviewIsNeverOffered() {
        long someone = TestDatabase.addUser("otheruser");
        // typed by someone else and not reviewed yet, so it isn't listed
        TestDatabase.exec("INSERT INTO topics (name, search_query, parent_id, source, created_by) "
                + "VALUES ('Black Holes', 'black holes', ?, 'ai', ?)", TestDatabase.topicId("Physics"), someone);
        int holes = TestDatabase.topicId("Black Holes");
        quizVideo("video000001", "Black Holes");
        quizVideo("video000002", "Black Holes");
        quizVideo("video000003", "Black Holes");
        follow(me, "Physics");
        assertNull(placement(me, holes));
        assertEquals(MasteryRepository.Refusal.NOT_FOUND, repository.startPlacement(me, holes, now()).refusal());
    }

    @Test
    void twoVideosAreNotEnoughAndItSaysWhy() {
        follow(me, "Algebra 2");
        quizVideo("video000001", "Algebra 2");
        quizVideo("video000002", "Algebra 2");
        Placement offered = placement(me, algebra);
        assertEquals("needs_videos", offered.status());
        assertEquals(2, offered.videos());
        MasteryRepository.Start start = repository.startPlacement(me, algebra, now());
        assertEquals(MasteryRepository.Refusal.NOT_NOW, start.refusal());
        assertEquals(Placement.needsVideosHint("Algebra 2", 2), start.message());
    }

    @Test
    void unseenQuestionsAreDrawnFirst() {
        follow(me, "Algebra 2");
        threeAlgebraQuizzes();
        quizVideo("video000004", "Algebra 2");
        // question 0 of every video answered under the video: 8 unseen questions are left
        for (String video : List.of("video000001", "video000002", "video000003", "video000004")) {
            answer(me, video, 0, false, 10);
        }
        startPlacement().questions().forEach(q -> assertTrue(!q.question().equals("What do plants use?"), q.question()));
    }

    @Test
    void aLevelCheckpointAndAPlacementCantBeOpenTogether() {
        follow(me, "Calculus");
        readyForLevelTwo(me);
        quizVideo("video000005", "Calculus");
        quizVideo("video000006", "Calculus");
        quizVideo("video000007", "Calculus");
        assertNull(repository.start(me, algebra, now()).refusal());

        MasteryRepository.Start placement = repository.startPlacement(me, TestDatabase.topicId("Calculus"), now());
        assertEquals(MasteryRepository.Refusal.NOT_NOW, placement.refusal());
        assertTrue(placement.message().startsWith("Finish your Algebra 2 checkpoint first."), placement.message());
    }

    @Test
    void anOpenPlacementIsntResumedAsALevelCheckpoint() {
        follow(me, "Algebra 2");
        readyForLevelTwo(me);
        quizVideo("video000003", "Algebra 2");
        startPlacement();
        MasteryRepository.Start level = repository.start(me, algebra, now());
        assertEquals(MasteryRepository.Refusal.NOT_NOW, level.refusal());
        assertTrue(level.message().startsWith("Finish your Algebra 2 placement first."), level.message());
        // and the level list doesn't call it an open checkpoint
        assertEquals("ready", repository.overview(me, now()).topics().get(0).status());
    }

    @Test
    void placementsCountTowardTheTenADay() {
        follow(me, "Algebra 2");
        threeAlgebraQuizzes();
        for (int i = 0; i < MasteryRules.STARTS_PER_DAY; i++) {
            TestDatabase.exec("""
                    INSERT INTO mastery_checkpoints (user_id, topic_id, from_level, started_at, expires_at, finished_at, result)
                    VALUES (?, ?, 1, now() - interval '2 hours', now() - interval '90 minutes', now() - interval '90 minutes', 'expired')
                    """, me, TestDatabase.topicId("Calculus"));
        }
        assertEquals(MasteryRepository.Refusal.DAILY_LIMIT, repository.startPlacement(me, algebra, now()).refusal());
    }

    @Test
    void parallelPlacementStartsOpenOne() throws Exception {
        follow(me, "Algebra 2");
        threeAlgebraQuizzes();
        int requests = 20;
        ExecutorService pool = Executors.newFixedThreadPool(requests);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<MasteryRepository.Start>> results = new ArrayList<>();
        for (int i = 0; i < requests; i++) {
            results.add(pool.submit(() -> {
                go.await();
                return repository.startPlacement(me, algebra, now());
            }));
        }
        go.countDown();
        Set<Long> ids = new HashSet<>();
        for (Future<MasteryRepository.Start> result : results) {
            ids.add(result.get().checkpoint().id());
        }
        pool.shutdown();
        assertEquals(1, ids.size());
        assertEquals(1, TestDatabase.number("SELECT count(*) FROM mastery_checkpoints"));
    }

    @Test
    void someoneElsesPlacementIsNotOpenForMe() {
        follow(me, "Algebra 2");
        threeAlgebraQuizzes();
        MasteryRepository.Checkpoint mine = startPlacement();
        long someoneElse = TestDatabase.addUser("otheruser");
        assertEquals(MasteryRepository.AnswerRefusal.NOT_OPEN,
                repository.answer(someoneElse, mine.id(), 0, 1, now()).refusal());
        assertEquals(0, TestDatabase.number("SELECT count(choice) FROM mastery_checkpoint_questions"));
    }

    @Test
    void checksRefuseBadKindsAndLevels() {
        // a level checkpoint can't start from 0, a placement can't start past 1, and only two kinds exist
        assertThrows(RuntimeException.class, () -> TestDatabase.exec(
                "INSERT INTO mastery_checkpoints (user_id, topic_id, kind, from_level, expires_at) VALUES (?, ?, 'level', 0, now() + interval '30 minutes')",
                me, algebra));
        assertThrows(RuntimeException.class, () -> TestDatabase.exec(
                "INSERT INTO mastery_checkpoints (user_id, topic_id, kind, from_level, expires_at) VALUES (?, ?, 'placement', 2, now() + interval '30 minutes')",
                me, algebra));
        assertThrows(RuntimeException.class, () -> TestDatabase.exec(
                "INSERT INTO mastery_checkpoints (user_id, topic_id, kind, from_level, expires_at) VALUES (?, ?, 'quiz', 1, now() + interval '30 minutes')",
                me, algebra));
        TestDatabase.exec("INSERT INTO mastery_checkpoints (user_id, topic_id, kind, from_level, expires_at) "
                + "VALUES (?, ?, 'placement', 0, now() + interval '30 minutes')", me, algebra);
        assertEquals("placement", TestDatabase.text("SELECT kind FROM mastery_checkpoints"));
    }
}
