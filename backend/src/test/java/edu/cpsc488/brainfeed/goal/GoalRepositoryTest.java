package edu.cpsc488.brainfeed.goal;

import edu.cpsc488.brainfeed.db.TestDatabase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// GoalRepository and LearningActions against the real test database, with events put in by hand at
// exact times around UTC midnight.
class GoalRepositoryTest {

    static final LocalDate TODAY = LocalDate.of(2026, 12, 7);
    static final String QUIZ = """
            [{"question":"What do plants use?","options":["Sand","Sunlight","Salt","Rocks"],"answerIndex":1,"explanation":"Photosynthesis uses sunlight."},
             {"question":"Where does it happen?","options":["Leaves","Roots","Seeds","Soil"],"answerIndex":0,"explanation":"Leaves have chloroplasts."},
             {"question":"What gas comes out?","options":["Helium","Neon","Argon","Oxygen"],"answerIndex":3,"explanation":"Plants give off oxygen."}]
            """;

    GoalRepository goals;
    long user;
    long otherUser;

    @BeforeEach
    void setUp() {
        TestDatabase.reset();
        goals = new GoalRepository(TestDatabase.get());
        user = TestDatabase.addUser("testuser");
        otherUser = TestDatabase.addUser("otheruser");
        for (int i = 1; i <= 3; i++) {
            String id = String.format("video%06d", i);
            TestDatabase.addVideo(id, TestDatabase.topicId("Math"));
            TestDatabase.exec("INSERT INTO video_study (youtube_id, summary, questions, model) VALUES (?, 'Plants make food.', CAST(? AS jsonb), 'test')",
                    id, QUIZ);
        }
    }

    static void answer(long userId, String video, int question, boolean correct, String at) {
        TestDatabase.exec("""
                INSERT INTO quiz_attempts (user_id, youtube_id, question_index, choice, correct, points, answered_at)
                VALUES (?, ?, ?, 0, ?, ?, CAST(? AS timestamptz))
                """, userId, video, question, correct, correct ? 10 : 0, at);
    }

    static void clear(long userId, String video, int question, String at) {
        TestDatabase.exec("INSERT INTO missed_question_clears (user_id, youtube_id, question_index, cleared_at) "
                + "VALUES (?, ?, ?, CAST(? AS timestamptz))", userId, video, question, at);
    }

    static void flashcardReviews(long userId, LocalDate day, int reviews) {
        TestDatabase.exec("INSERT INTO flashcard_review_days (user_id, day, reviews) VALUES (?, ?, ?)", userId, day, reviews);
    }

    // A finished checkpoint started at startedAt, with one question per entry of answers:
    // null for unanswered, otherwise [correct, answeredAt].
    static void checkpoint(long userId, String startedAt, Object[]... answers) {
        long id = TestDatabase.number("""
                INSERT INTO mastery_checkpoints (user_id, topic_id, from_level, started_at, expires_at, finished_at, result)
                VALUES (?, ?, 1, CAST(? AS timestamptz), CAST(? AS timestamptz) + interval '30 minutes',
                        CAST(? AS timestamptz) + interval '30 minutes', 'failed')
                RETURNING id
                """, userId, TestDatabase.topicId("Math"), startedAt, startedAt, startedAt);
        for (int position = 0; position < answers.length; position++) {
            Object[] answer = answers[position];
            if (answer == null) {
                TestDatabase.exec("INSERT INTO mastery_checkpoint_questions (checkpoint_id, position, youtube_id, question_index) "
                        + "VALUES (?, ?, 'video000003', ?)", id, position, position);
            } else {
                TestDatabase.exec("""
                        INSERT INTO mastery_checkpoint_questions (checkpoint_id, position, youtube_id, question_index, choice, correct, answered_at)
                        VALUES (?, ?, 'video000003', ?, 0, ?, CAST(? AS timestamptz))
                        """, id, position, position, answer[0], answer[1]);
            }
        }
    }

    private int doneToday(long userId) {
        return goals.status(userId, TODAY).orElseThrow().doneToday();
    }

    @Test
    void rightFirstAnswersCountAndWrongOnesDont() {
        answer(user, "video000001", 0, true, "2026-12-07T10:00:00Z");
        answer(user, "video000001", 1, true, "2026-12-07T23:59:59Z");
        answer(user, "video000001", 2, false, "2026-12-07T11:00:00Z");
        assertEquals(2, doneToday(user));
    }

    @Test
    void theDayRunsFromMidnightToMidnightUtc() {
        answer(user, "video000001", 0, true, "2026-12-06T23:59:59.999Z");
        answer(user, "video000001", 1, true, "2026-12-07T00:00:00Z");
        answer(user, "video000001", 2, true, "2026-12-08T00:00:00Z");
        clear(user, "video000002", 0, "2026-12-06T23:59:59Z");
        clear(user, "video000002", 1, "2026-12-07T00:00:01Z");
        // a different offset is the same moment: 7pm in New York on Dec 6 is midnight UTC on Dec 7
        clear(user, "video000002", 2, "2026-12-06T19:00:00-05:00");
        assertEquals(3, doneToday(user));
    }

    @Test
    void rightReviewRetriesCount() {
        clear(user, "video000001", 0, "2026-12-07T09:00:00Z");
        clear(user, "video000001", 1, "2026-12-07T09:01:00Z");
        assertEquals(2, doneToday(user));
    }

    @Test
    void rightCheckpointAnswersCountEvenFromACheckpointStartedBeforeMidnight() {
        checkpoint(user, "2026-12-06T23:45:00Z",
                new Object[]{true, "2026-12-06T23:50:00Z"},
                new Object[]{true, "2026-12-07T00:05:00Z"},
                new Object[]{false, "2026-12-07T00:06:00Z"},
                null);
        checkpoint(user, "2026-12-07T12:00:00Z",
                new Object[]{true, "2026-12-07T12:01:00Z"},
                new Object[]{true, "2026-12-07T12:02:00Z"});
        assertEquals(3, doneToday(user));
    }

    @Test
    void flashcardReviewsCountOnlyForToday() {
        flashcardReviews(user, TODAY.minusDays(1), 9);
        flashcardReviews(user, TODAY, 4);
        assertEquals(4, doneToday(user));
    }

    @Test
    void everyKindAddsUpAndOtherPeoplesDontCount() {
        answer(user, "video000001", 0, true, "2026-12-07T10:00:00Z");
        clear(user, "video000002", 0, "2026-12-07T10:01:00Z");
        checkpoint(user, "2026-12-07T10:02:00Z", new Object[]{true, "2026-12-07T10:03:00Z"});
        flashcardReviews(user, TODAY, 2);

        answer(otherUser, "video000001", 0, true, "2026-12-07T10:00:00Z");
        clear(otherUser, "video000002", 0, "2026-12-07T10:01:00Z");
        checkpoint(otherUser, "2026-12-07T10:02:00Z", new Object[]{true, "2026-12-07T10:03:00Z"});
        flashcardReviews(otherUser, TODAY, 7);

        assertEquals(5, doneToday(user));
        assertEquals(10, doneToday(otherUser));
    }

    @Test
    void answersToABannedVideoStillCount() {
        answer(user, "video000001", 0, true, "2026-12-07T10:00:00Z");
        TestDatabase.exec("DELETE FROM video_study WHERE youtube_id = 'video000001'");
        assertEquals(1, doneToday(user));
    }

    @Test
    void theGoalStartsAtFiveAndIsMetAtFive() {
        GoalRepository.Status status = goals.status(user, TODAY).orElseThrow();
        assertEquals(DailyGoal.DEFAULT, status.dailyGoal());
        assertEquals(0, status.doneToday());
        assertFalse(status.met());
        assertEquals(TODAY, status.today());

        flashcardReviews(user, TODAY, 4);
        assertFalse(goals.status(user, TODAY).orElseThrow().met());
        TestDatabase.exec("UPDATE flashcard_review_days SET reviews = 5 WHERE user_id = ?", user);
        assertTrue(goals.status(user, TODAY).orElseThrow().met());
    }

    @Test
    void changingTheGoalChangesWhenItsMet() {
        flashcardReviews(user, TODAY, 4);
        assertTrue(goals.setGoal(user, 3));
        GoalRepository.Status status = goals.status(user, TODAY).orElseThrow();
        assertEquals(3, status.dailyGoal());
        assertTrue(status.met());
        assertTrue(goals.setGoal(user, 20));
        assertFalse(goals.status(user, TODAY).orElseThrow().met());
        // only the caller's goal changed
        assertEquals(5, goals.status(otherUser, TODAY).orElseThrow().dailyGoal());
    }

    @Test
    void aMissingUserHasNoStatusAndNoGoalToSet() {
        assertTrue(goals.status(999_999_999L, TODAY).isEmpty());
        assertFalse(goals.setGoal(999_999_999L, 10));
    }

    @Test
    void theDatabaseRefusesOtherGoals() {
        for (int goal : new int[]{0, 4, 6, 21, -5}) {
            assertThrows(RuntimeException.class,
                    () -> TestDatabase.exec("UPDATE users SET daily_goal = ? WHERE id = ?", goal, user), "goal " + goal);
        }
        assertThrows(RuntimeException.class, () -> TestDatabase.exec(
                "INSERT INTO flashcard_review_days (user_id, day, reviews) VALUES (?, ?, 0)", user, TODAY));
    }

    @Test
    void noStreakYet() {
        GoalRepository.Status status = goals.status(user, TODAY).orElseThrow();
        assertEquals(0, status.streak());
        assertEquals(0, status.freezesHeld());
        assertTrue(status.freezesUsed().isEmpty());
    }

    @Test
    void readingTheGoalSpendsAFreezeOwedAndShowsTheDay() {
        TestDatabase.exec("INSERT INTO quiz_streaks (user_id, current_days, last_day, freezes_held) VALUES (?, 9, ?, 1)",
                user, TODAY.minusDays(2));
        GoalRepository.Status status = goals.status(user, TODAY).orElseThrow();
        assertEquals(9, status.streak());
        assertEquals(0, status.freezesHeld());
        assertEquals(List.of(TODAY.minusDays(1)), status.freezesUsed());

        // reading again changes nothing
        assertEquals(status, goals.status(user, TODAY).orElseThrow());
        assertEquals(1, TestDatabase.number("SELECT count(*) FROM streak_freezes_used WHERE user_id = ?", user));
    }

    @Test
    void aStreakThatRanOutOfFreezesShowsZero() {
        TestDatabase.exec("INSERT INTO quiz_streaks (user_id, current_days, last_day, freezes_held) VALUES (?, 9, ?, 1)",
                user, TODAY.minusDays(3));
        GoalRepository.Status status = goals.status(user, TODAY).orElseThrow();
        assertEquals(0, status.streak());
        assertEquals(0, status.freezesHeld());
        assertEquals(List.of(TODAY.minusDays(2)), status.freezesUsed());
    }

    @Test
    void onlyTheFiveNewestFreezesFromTheLastThirtyDaysAreListed() {
        TestDatabase.exec("INSERT INTO quiz_streaks (user_id, current_days, last_day) VALUES (?, 40, ?)", user, TODAY);
        for (int daysAgo : new int[]{31, 40, 2, 5, 9, 12, 20, 30}) {
            TestDatabase.exec("INSERT INTO streak_freezes_used (user_id, day) VALUES (?, ?)", user, TODAY.minusDays(daysAgo));
        }
        TestDatabase.exec("INSERT INTO streak_freezes_used (user_id, day) VALUES (?, ?)", otherUser, TODAY.minusDays(1));
        List<LocalDate> expected = List.of(TODAY.minusDays(2), TODAY.minusDays(5), TODAY.minusDays(9),
                TODAY.minusDays(12), TODAY.minusDays(20));
        assertEquals(expected, goals.status(user, TODAY).orElseThrow().freezesUsed());
    }

    @Test
    void parallelReadsSpendTheFreezeOnce() throws Exception {
        TestDatabase.exec("INSERT INTO quiz_streaks (user_id, current_days, last_day, freezes_held) VALUES (?, 9, ?, 2)",
                user, TODAY.minusDays(2));
        ExecutorService pool = Executors.newFixedThreadPool(16);
        try {
            List<Future<GoalRepository.Status>> reads = new ArrayList<>();
            for (int i = 0; i < 30; i++) {
                reads.add(pool.submit(() -> goals.status(user, TODAY).orElseThrow()));
            }
            for (Future<GoalRepository.Status> read : reads) {
                assertEquals(9, read.get().streak());
                assertEquals(1, read.get().freezesHeld());
            }
        } finally {
            pool.shutdown();
        }
        assertEquals(1, TestDatabase.number("SELECT count(*) FROM streak_freezes_used WHERE user_id = ?", user));
        assertEquals(1, TestDatabase.number("SELECT freezes_held FROM quiz_streaks WHERE user_id = ?", user));
    }

    @Test
    void deletingTheAccountDeletesItsGoalData() {
        flashcardReviews(user, TODAY, 2);
        TestDatabase.exec("INSERT INTO streak_freezes_used (user_id, day) VALUES (?, ?)", user, TODAY.minusDays(1));
        flashcardReviews(otherUser, TODAY, 2);
        TestDatabase.exec("DELETE FROM users WHERE id = ?", user);
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM flashcard_review_days WHERE user_id = ?", user));
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM streak_freezes_used WHERE user_id = ?", user));
        assertEquals(1, TestDatabase.number("SELECT count(*) FROM flashcard_review_days WHERE user_id = ?", otherUser));
    }
}
