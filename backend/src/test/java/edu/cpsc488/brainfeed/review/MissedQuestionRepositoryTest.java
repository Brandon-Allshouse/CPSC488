package edu.cpsc488.brainfeed.review;

import edu.cpsc488.brainfeed.db.TestDatabase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// The missed list and retries against a real Postgres: whose rows show up, what's left out,
// grouping, the cap, cascades, CHECKs and parallel retries.
class MissedQuestionRepositoryTest {

    static final String VIDEO = "video000001";
    static final String OTHER_VIDEO = "video000002";
    // answers: question 0 is option 1, question 1 is option 0, question 2 is option 3
    static final String QUIZ = """
            [{"question":"What do plants use?","options":["Sand","Sunlight","Salt","Rocks"],"answerIndex":1,"explanation":"Photosynthesis uses sunlight."},
             {"question":"Where does it happen?","options":["Leaves","Roots","Seeds","Soil"],"answerIndex":0,"explanation":"Leaves have chloroplasts."},
             {"question":"What gas comes out?","options":["Helium","Neon","Argon","Oxygen"],"answerIndex":3,"explanation":"Plants give off oxygen."}]
            """;

    MissedQuestionRepository repository;
    long me;

    @BeforeEach
    void setUp() {
        TestDatabase.reset();
        repository = new MissedQuestionRepository(TestDatabase.get());
        me = TestDatabase.addUser("testuser");
        addQuizVideo(VIDEO, "Math");
    }

    static void addQuizVideo(String youtubeId, String topic) {
        TestDatabase.addVideo(youtubeId, TestDatabase.topicId(topic));
        TestDatabase.exec("INSERT INTO video_study (youtube_id, summary, questions, model) VALUES (?, 'Plants make food.', CAST(? AS jsonb), 'test')",
                youtubeId, QUIZ);
    }

    /** A first answer, {@code minutesAgo} minutes ago. */
    static void answer(long userId, String youtubeId, int question, int choice, boolean correct, int minutesAgo) {
        TestDatabase.exec("""
                INSERT INTO quiz_attempts (user_id, youtube_id, question_index, choice, correct, points, answered_at)
                VALUES (?, ?, ?, ?, ?, ?, now() - (? * interval '1 minute'))
                """, userId, youtubeId, question, choice, correct, correct ? 10 : 0, minutesAgo);
    }

    static void miss(long userId, String youtubeId, int question, int minutesAgo) {
        // choice 2 is wrong for every question in QUIZ
        answer(userId, youtubeId, question, 2, false, minutesAgo);
    }

    static long clears() {
        return TestDatabase.number("SELECT count(*) FROM missed_question_clears");
    }

    private List<MissedQuestionRepository.Question> allQuestions(long userId) {
        List<MissedQuestionRepository.Question> all = new ArrayList<>();
        repository.list(userId).topics().forEach(topic -> all.addAll(topic.questions()));
        return all;
    }

    @Test
    void onlyMyOwnWrongFirstAnswersShowUp() {
        long someoneElse = TestDatabase.addUser("otheruser");
        miss(me, VIDEO, 0, 5);
        answer(me, VIDEO, 1, 0, true, 4);
        miss(someoneElse, VIDEO, 2, 3);

        MissedQuestionRepository.MissedQuestions mine = repository.list(me);
        assertEquals(1, mine.total());
        MissedQuestionRepository.Question question = mine.topics().get(0).questions().get(0);
        assertEquals(VIDEO, question.youtubeId());
        assertEquals("Video " + VIDEO, question.videoTitle());
        assertEquals("Test Channel", question.creator());
        assertEquals(0, question.questionIndex());
        assertEquals("What do plants use?", question.question());
        assertEquals(List.of("Sand", "Sunlight", "Salt", "Rocks"), question.options());
        assertEquals(2, question.yourChoice());

        List<MissedQuestionRepository.Question> theirs = allQuestions(someoneElse);
        assertEquals(1, theirs.size());
        assertEquals(2, theirs.get(0).questionIndex());
    }

    @Test
    void nobodyWithNoMissesGetsAnEmptyList() {
        answer(me, VIDEO, 0, 1, true, 1);
        MissedQuestionRepository.MissedQuestions list = repository.list(me);
        assertEquals(0, list.total());
        assertTrue(list.topics().isEmpty());
    }

    @Test
    void clearedQuestionsAreLeftOut() {
        miss(me, VIDEO, 0, 2);
        miss(me, VIDEO, 1, 1);
        TestDatabase.exec("INSERT INTO missed_question_clears (user_id, youtube_id, question_index) VALUES (?, ?, 0)", me, VIDEO);

        List<MissedQuestionRepository.Question> left = allQuestions(me);
        assertEquals(1, left.size());
        assertEquals(1, left.get(0).questionIndex());
    }

    @Test
    void someoneElsesClearDoesNotClearMine() {
        long someoneElse = TestDatabase.addUser("otheruser");
        miss(me, VIDEO, 0, 2);
        miss(someoneElse, VIDEO, 0, 1);
        assertTrue(repository.retry(someoneElse, VIDEO, 0, 1).isPresent());

        assertEquals(1, repository.list(me).total());
        assertEquals(0, repository.list(someoneElse).total());
    }

    @Test
    void bannedVideosAndDeletedQuizzesAreLeftOut() {
        addQuizVideo(OTHER_VIDEO, "Math");
        miss(me, VIDEO, 0, 2);
        miss(me, OTHER_VIDEO, 0, 1);
        // banning deletes the video (and its quiz); a rewritten quiz deletes just the quiz
        TestDatabase.exec("DELETE FROM videos WHERE youtube_id = ?", VIDEO);
        TestDatabase.exec("DELETE FROM video_study WHERE youtube_id = ?", OTHER_VIDEO);

        assertEquals(0, repository.list(me).total());
        assertTrue(repository.retry(me, VIDEO, 0, 1).isEmpty());
        assertTrue(repository.retry(me, OTHER_VIDEO, 0, 1).isEmpty());
        // the answers themselves are still there, just detached
        assertEquals(2, TestDatabase.number("SELECT count(*) FROM quiz_attempts WHERE youtube_id IS NULL"));
    }

    @Test
    void aNewQuizForTheSameVideoStartsFresh() {
        miss(me, VIDEO, 0, 1);
        TestDatabase.exec("DELETE FROM video_study WHERE youtube_id = ?", VIDEO);
        TestDatabase.exec("INSERT INTO video_study (youtube_id, summary, questions, model) VALUES (?, 'New summary.', CAST(? AS jsonb), 'test')",
                VIDEO, QUIZ);
        // the old miss was about the old questions, so it doesn't come back
        assertEquals(0, repository.list(me).total());
    }

    @Test
    void aQuestionPastTheEndOfTheQuizIsSkippedNotAnError() {
        String shortQuiz = "video000003";
        TestDatabase.addVideo(shortQuiz, TestDatabase.topicId("Math"));
        TestDatabase.exec("INSERT INTO video_study (youtube_id, summary, questions, model) VALUES (?, 'Short.', CAST(? AS jsonb), 'test')",
                shortQuiz, "[{\"question\":\"Only one?\",\"options\":[\"a\",\"b\",\"c\",\"d\"],\"answerIndex\":0,\"explanation\":\"Yes.\"}]");
        miss(me, shortQuiz, 2, 2);
        miss(me, VIDEO, 0, 1);

        List<MissedQuestionRepository.Question> left = allQuestions(me);
        assertEquals(1, left.size());
        assertEquals(VIDEO, left.get(0).youtubeId());
        assertEquals(1, repository.list(me).total());
        assertTrue(repository.retry(me, shortQuiz, 2, 0).isEmpty());
    }

    @Test
    void aBrokenStoredQuestionIsSkippedNotAnError() {
        String broken = "video000003";
        TestDatabase.addVideo(broken, TestDatabase.topicId("Math"));
        TestDatabase.exec("INSERT INTO video_study (youtube_id, summary, questions, model) VALUES (?, 'Broken.', CAST(? AS jsonb), 'test')",
                broken, "[{\"question\":\"No options\"}]");
        miss(me, broken, 0, 1);

        assertEquals(0, repository.list(me).total());
        assertTrue(repository.retry(me, broken, 0, 0).isEmpty());
    }

    @Test
    void topicsAreGroupedAndNewestMissComesFirst() {
        addQuizVideo(OTHER_VIDEO, "Algebra 2");
        addQuizVideo("video000003", "Algebra 2");
        miss(me, OTHER_VIDEO, 0, 30);
        miss(me, VIDEO, 0, 20);
        miss(me, VIDEO, 1, 15);
        miss(me, "video000003", 1, 10);

        MissedQuestionRepository.MissedQuestions list = repository.list(me);
        assertEquals(4, list.total());
        assertEquals(2, list.topics().size());

        MissedQuestionRepository.Topic algebra = list.topics().get(0);
        assertEquals(TestDatabase.topicId("Algebra 2"), algebra.topicId());
        assertEquals("Algebra 2", algebra.topic());
        assertEquals("Math", algebra.subject());
        assertEquals(List.of("video000003", OTHER_VIDEO),
                algebra.questions().stream().map(MissedQuestionRepository.Question::youtubeId).toList());

        MissedQuestionRepository.Topic math = list.topics().get(1);
        assertEquals("Math", math.topic());
        // Math is a subject itself, so it has no parent to name
        assertNull(math.subject());
        assertEquals(List.of(1, 0), math.questions().stream().map(MissedQuestionRepository.Question::questionIndex).toList());
        assertTrue(math.questions().get(0).missedAt().isAfter(math.questions().get(1).missedAt()));
    }

    @Test
    void onlyTheNewest200MissesShow() {
        int topic = TestDatabase.topicId("Math");
        // 70 videos with 3 misses each is 210; video 1 has the newest, video 70 the oldest
        TestDatabase.exec("""
                INSERT INTO videos (youtube_id, topic_id, title, channel_title, published_at)
                SELECT 'cap' || lpad(i::text, 8, '0'), ?, 'Video ' || i, 'Test Channel', now()
                FROM generate_series(1, 70) i
                """, topic);
        TestDatabase.exec("""
                INSERT INTO video_study (youtube_id, summary, questions, model)
                SELECT youtube_id, 'Plants make food.', CAST(? AS jsonb), 'test' FROM videos WHERE youtube_id LIKE 'cap%'
                """, QUIZ);
        TestDatabase.exec("""
                INSERT INTO quiz_attempts (user_id, youtube_id, question_index, choice, correct, points, answered_at)
                SELECT ?, 'cap' || lpad(i::text, 8, '0'), q, 2, false, 0, now() - ((i * 3 + q) * interval '1 second')
                FROM generate_series(1, 70) i, generate_series(0, 2) q
                """, me);

        MissedQuestionRepository.MissedQuestions list = repository.list(me);
        assertEquals(MissedQuestionRepository.LIMIT, list.total());
        List<MissedQuestionRepository.Question> all = allQuestions(me);
        assertEquals(200, all.size());
        assertEquals("cap00000001", all.get(0).youtubeId());
        assertFalse(all.stream().anyMatch(q -> q.youtubeId().equals("cap00000070")));
    }

    @Test
    void wrongRetryKeepsTheQuestion() {
        miss(me, VIDEO, 0, 1);
        MissedQuestionRepository.Retry retry = repository.retry(me, VIDEO, 0, 3).orElseThrow();
        assertFalse(retry.correct());
        assertFalse(retry.cleared());
        assertEquals(1, retry.answerIndex());
        assertEquals("Photosynthesis uses sunlight.", retry.explanation());
        assertEquals(1, repository.list(me).total());
        assertEquals(0, clears());
    }

    @Test
    void correctRetryClearsTheQuestionForGood() {
        miss(me, VIDEO, 0, 1);
        MissedQuestionRepository.Retry retry = repository.retry(me, VIDEO, 0, 1).orElseThrow();
        assertTrue(retry.correct());
        assertTrue(retry.cleared());
        assertEquals(0, repository.list(me).total());
        // a second go finds nothing to retry
        assertTrue(repository.retry(me, VIDEO, 0, 1).isEmpty());
        assertTrue(repository.retry(me, VIDEO, 0, 2).isEmpty());
        assertEquals(1, clears());
    }

    @Test
    void onlyQuestionsOnMyListCanBeRetried() {
        long someoneElse = TestDatabase.addUser("otheruser");
        answer(me, VIDEO, 1, 0, true, 2);
        miss(someoneElse, VIDEO, 2, 1);

        // answered right, never answered, someone else's, and a video we don't have
        assertTrue(repository.retry(me, VIDEO, 1, 0).isEmpty());
        assertTrue(repository.retry(me, VIDEO, 0, 1).isEmpty());
        assertTrue(repository.retry(me, VIDEO, 2, 3).isEmpty());
        assertTrue(repository.retry(me, "video000009", 0, 1).isEmpty());
        assertEquals(0, clears());
    }

    @Test
    void retriesNeverTouchScores() {
        miss(me, VIDEO, 0, 3);
        answer(me, VIDEO, 1, 0, true, 2);
        TestDatabase.exec("INSERT INTO quiz_streaks (user_id, current_days, last_day) VALUES (?, 1, current_date)", me);
        String before = scores();

        repository.retry(me, VIDEO, 0, 3);
        repository.retry(me, VIDEO, 0, 1);

        assertEquals(before, scores());
    }

    // Every quiz attempt and streak as one string, to prove a retry never changes points or streaks.
    static String scores() {
        return TestDatabase.text("""
                SELECT (SELECT string_agg(concat_ws(',', user_id, youtube_id, question_index, choice, correct, points, answered_at), ';' ORDER BY id)
                        FROM quiz_attempts)
                       || '|' || (SELECT coalesce(string_agg(concat_ws(',', user_id, current_days, last_day), ';'), '') FROM quiz_streaks)
                """);
    }

    @Test
    void deletingTheUserDeletesTheirClears() {
        miss(me, VIDEO, 0, 1);
        repository.retry(me, VIDEO, 0, 1);
        assertEquals(1, clears());
        TestDatabase.exec("DELETE FROM users WHERE id = ?", me);
        assertEquals(0, clears());
    }

    @Test
    void deletingTheVideoOrItsQuizDeletesTheClears() {
        addQuizVideo(OTHER_VIDEO, "Math");
        miss(me, VIDEO, 0, 2);
        miss(me, OTHER_VIDEO, 0, 1);
        repository.retry(me, VIDEO, 0, 1);
        repository.retry(me, OTHER_VIDEO, 0, 1);
        assertEquals(2, clears());

        TestDatabase.exec("DELETE FROM videos WHERE youtube_id = ?", VIDEO);
        assertEquals(1, clears());
        TestDatabase.exec("DELETE FROM video_study WHERE youtube_id = ?", OTHER_VIDEO);
        assertEquals(0, clears());
    }

    @Test
    void theDatabaseRefusesBadClears() {
        String insert = "INSERT INTO missed_question_clears (user_id, youtube_id, question_index) VALUES (?, ?, ?)";
        assertThrows(RuntimeException.class, () -> TestDatabase.exec(insert, me, VIDEO, 3));
        assertThrows(RuntimeException.class, () -> TestDatabase.exec(insert, me, VIDEO, -1));
        // no quiz for this video, and no such user
        assertThrows(RuntimeException.class, () -> TestDatabase.exec(insert, me, "video000009", 0));
        assertThrows(RuntimeException.class, () -> TestDatabase.exec(insert, me + 1000, VIDEO, 0));
        TestDatabase.exec(insert, me, VIDEO, 0);
        assertThrows(RuntimeException.class, () -> TestDatabase.exec(insert, me, VIDEO, 0));
        assertEquals(1, clears());
    }

    @Test
    void twentyCorrectRetriesAtOnceClearItOnce() throws Exception {
        miss(me, VIDEO, 0, 1);
        ExecutorService pool = Executors.newFixedThreadPool(20);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<Optional<MissedQuestionRepository.Retry>>> sent = new ArrayList<>();
            for (int i = 0; i < 20; i++) {
                sent.add(pool.submit(() -> {
                    start.await();
                    return repository.retry(me, VIDEO, 0, 1);
                }));
            }
            start.countDown();
            int cleared = 0;
            for (Future<Optional<MissedQuestionRepository.Retry>> result : sent) {
                if (result.get().isPresent()) {
                    assertTrue(result.get().get().cleared());
                    cleared++;
                }
            }
            assertEquals(1, cleared);
        } finally {
            pool.shutdown();
        }
        assertEquals(1, clears());
        assertEquals(0, repository.list(me).total());
    }
}
