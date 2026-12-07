package edu.cpsc488.brainfeed.progress;

import edu.cpsc488.brainfeed.db.TestDatabase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

// Earning and spending streak freezes through QuizAttemptRepository, and how the leaderboard shows
// a frozen streak, against a real Postgres with a clock we can move.
class StreakFreezeRepositoryTest {

    ProgressRepositoryTest.MovableClock clock;
    QuizAttemptRepository attempts;
    LeaderboardRepository leaderboard;
    long user;
    int math;
    int videos;

    @BeforeEach
    void setUp() {
        TestDatabase.reset();
        clock = new ProgressRepositoryTest.MovableClock();
        attempts = new QuizAttemptRepository(TestDatabase.get(), clock);
        leaderboard = new LeaderboardRepository(TestDatabase.get());
        user = TestDatabase.addUser("testuser");
        math = TestDatabase.topicId("Math");
        videos = 0;
    }

    // A new math video with a 2-question quiz (answers: option 1, then option 0).
    private String quiz() {
        String id = String.format("video%06d", ++videos);
        TestDatabase.addVideo(id, math);
        QuizApiTest.addQuiz(id);
        return id;
    }

    private int answerRight() {
        return attempts.record(user, quiz(), 0, 1, true).orElseThrow().streak();
    }

    private long held() {
        return TestDatabase.number("SELECT freezes_held FROM quiz_streaks WHERE user_id = ?", user);
    }

    private long usedOn(LocalDate day) {
        return TestDatabase.number("SELECT count(*) FROM streak_freezes_used WHERE user_id = ? AND day = ?", user, day);
    }

    // The streak as it was at the end of a day: current_days long, last counted on lastDay.
    private void streak(int days, LocalDate lastDay, int freezes) {
        TestDatabase.exec("INSERT INTO quiz_streaks (user_id, current_days, last_day, freezes_held) VALUES (?, ?, ?, ?)",
                user, days, lastDay, freezes);
    }

    @Test
    void aFreezeIsEarnedOnDaySevenAndFourteenAndAtMostTwoAreHeld() {
        for (int day = 1; day <= 21; day++) {
            assertEquals(day, answerRight());
            long expected = day < 7 ? 0 : day < 14 ? 1 : 2;
            assertEquals(expected, held(), "day " + day);
            clock.plusDays(1);
        }
    }

    @Test
    void moreAnswersOnDaySevenEarnOnlyOne() {
        streak(6, clock.today().minusDays(1), 0);
        assertEquals(7, answerRight());
        assertEquals(7, answerRight());
        assertEquals(7, answerRight());
        assertEquals(1, held());
    }

    @Test
    void parallelAnswersOnDaySevenEarnOnlyOne() throws Exception {
        streak(6, clock.today().minusDays(1), 0);
        List<String> quizzes = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            quizzes.add(quiz());
        }
        ExecutorService pool = Executors.newFixedThreadPool(16);
        try {
            List<Future<?>> results = new ArrayList<>();
            for (String video : quizzes) {
                results.add(pool.submit(() -> attempts.record(user, video, 0, 1, true)));
                results.add(pool.submit(() -> attempts.record(user, video, 1, 0, true)));
            }
            for (Future<?> result : results) {
                result.get();
            }
        } finally {
            pool.shutdown();
        }
        assertEquals(7, TestDatabase.number("SELECT current_days FROM quiz_streaks WHERE user_id = ?", user));
        assertEquals(1, held());
    }

    @Test
    void aFreezeCoversAMissedDayAndTheStreakGoesOn() {
        LocalDate today = clock.today();
        streak(9, today.minusDays(2), 1);
        assertEquals(10, answerRight());
        assertEquals(0, held());
        assertEquals(1, usedOn(today.minusDays(1)));
    }

    @Test
    void twoFreezesCoverTwoMissedDays() {
        LocalDate today = clock.today();
        streak(20, today.minusDays(3), 2);
        assertEquals(21, answerRight());
        assertEquals(1, usedOn(today.minusDays(2)));
        assertEquals(1, usedOn(today.minusDays(1)));
        // day 21 is a multiple of 7, so one comes straight back
        assertEquals(1, held());
    }

    @Test
    void twoMissedDaysWithOneFreezeEndTheStreak() {
        LocalDate today = clock.today();
        streak(9, today.minusDays(3), 1);
        assertEquals(1, answerRight());
        assertEquals(0, held());
        // the freeze went on the first missed day, as if it had been spent that midnight
        assertEquals(1, usedOn(today.minusDays(2)));
        assertEquals(0, usedOn(today.minusDays(1)));
    }

    @Test
    void aWrongAnswerAlsoSpendsTheFreezeAndKeepsTheStreak() {
        LocalDate today = clock.today();
        streak(9, today.minusDays(2), 1);
        assertEquals(9, attempts.record(user, quiz(), 0, 2, false).orElseThrow().streak());
        assertEquals(0, held());
        assertEquals(1, usedOn(today.minusDays(1)));
        // the right answer later today still counts as the next day in a row
        assertEquals(10, answerRight());
    }

    @Test
    void parallelAnswersAfterAMissedDaySpendOneFreeze() throws Exception {
        LocalDate today = clock.today();
        streak(9, today.minusDays(2), 2);
        List<String> quizzes = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            quizzes.add(quiz());
        }
        ExecutorService pool = Executors.newFixedThreadPool(16);
        try {
            List<Future<?>> results = new ArrayList<>();
            for (String video : quizzes) {
                results.add(pool.submit(() -> attempts.record(user, video, 0, 2, false)));
                results.add(pool.submit(() -> attempts.record(user, video, 1, 0, true)));
            }
            for (Future<?> result : results) {
                result.get();
            }
        } finally {
            pool.shutdown();
        }
        assertEquals(1, held());
        assertEquals(1, TestDatabase.number("SELECT count(*) FROM streak_freezes_used WHERE user_id = ?", user));
        assertEquals(10, TestDatabase.number("SELECT current_days FROM quiz_streaks WHERE user_id = ?", user));
    }

    @Test
    void theLeaderboardShowsAStreakAFreezeWillSave() {
        attempts.record(user, quiz(), 0, 1, true);
        LocalDate today = clock.today();
        // last answered two days ago: one missed day, not yet spent
        TestDatabase.exec("UPDATE quiz_streaks SET current_days = 5, last_day = ?, freezes_held = 1 WHERE user_id = ?",
                today.minusDays(2), user);
        assertEquals(5, leaderboard.forUser(user, Instant.EPOCH, today).orElseThrow().streak());
        assertEquals(5, leaderboard.top(Instant.EPOCH, today).get(0).streak());

        // without the freeze it has ended
        TestDatabase.exec("UPDATE quiz_streaks SET freezes_held = 0 WHERE user_id = ?", user);
        assertEquals(0, leaderboard.forUser(user, Instant.EPOCH, today).orElseThrow().streak());

        // and one freeze can't cover two missed days
        TestDatabase.exec("UPDATE quiz_streaks SET last_day = ?, freezes_held = 1 WHERE user_id = ?", today.minusDays(3), user);
        assertEquals(0, leaderboard.forUser(user, Instant.EPOCH, today).orElseThrow().streak());
    }

    @Test
    void theDatabaseRefusesMoreThanTwoFreezes() {
        streak(1, clock.today(), 0);
        assertThrows(RuntimeException.class,
                () -> TestDatabase.exec("UPDATE quiz_streaks SET freezes_held = 3 WHERE user_id = ?", user));
        assertThrows(RuntimeException.class,
                () -> TestDatabase.exec("UPDATE quiz_streaks SET freezes_held = -1 WHERE user_id = ?", user));
    }
}
