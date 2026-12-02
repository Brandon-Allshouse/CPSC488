package edu.cpsc488.brainfeed.auth;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

// The sliding-window counter behind the login and request limits, including many threads at once.
class LoginRateLimiterTest {

    @Test
    void locksOutAfterThreeFailedLogins() {
        LoginRateLimiter limiter = new LoginRateLimiter(3, Duration.ofMinutes(15));
        String key = "email:test@sru.edu";

        for (int i = 0; i < 3; i++) {
            assertFalse(limiter.isLimited(key));
            limiter.record(key);
        }
        assertTrue(limiter.isLimited(key));

        // someone else shouldn't get locked out because of this one
        assertFalse(limiter.isLimited("email:other@sru.edu"));
    }

    @Test
    void tryRecordCountsUntilTheLimitThenRefusesWithoutCounting() {
        LoginRateLimiter limiter = new LoginRateLimiter(2, Duration.ofMinutes(1));
        assertTrue(limiter.tryRecord("ip:203.0.113.7"));
        assertTrue(limiter.tryRecord("ip:203.0.113.7"));
        assertFalse(limiter.tryRecord("ip:203.0.113.7"));
        assertTrue(limiter.isLimited("ip:203.0.113.7"));
        // the refused one wasn't counted, so giving one back frees exactly one attempt
        limiter.undoLast("ip:203.0.113.7");
        assertTrue(limiter.tryRecord("ip:203.0.113.7"));
        assertFalse(limiter.tryRecord("ip:203.0.113.7"));
        assertTrue(limiter.tryRecord("ip:203.0.113.8"));
    }

    @Test
    void tryRecordWithNoAttemptsAllowedLeavesNothingBehind() {
        LoginRateLimiter limiter = new LoginRateLimiter(0, Duration.ofMinutes(1));
        assertFalse(limiter.tryRecord("testuser"));
        assertEquals(0, limiter.trackedKeys());
    }

    @Test
    void manyTryRecordsAtOnceNeverGoOverTheLimit() throws Exception {
        LoginRateLimiter limiter = new LoginRateLimiter(20, Duration.ofMinutes(1));
        ExecutorService pool = Executors.newFixedThreadPool(16);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<Boolean>> results = new ArrayList<>();
            for (int i = 0; i < 200; i++) {
                results.add(pool.submit(() -> {
                    start.await();
                    return limiter.tryRecord("ip:203.0.113.7");
                }));
            }
            start.countDown();
            int allowed = 0;
            for (Future<Boolean> result : results) {
                if (result.get()) {
                    allowed++;
                }
            }
            assertEquals(20, allowed);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void undoLastTakesBackOneAttemptAndForgetsAnEmptyKey() {
        LoginRateLimiter limiter = new LoginRateLimiter(2, Duration.ofMinutes(1));
        limiter.record("testuser");
        limiter.record("testuser");
        assertTrue(limiter.isLimited("testuser"));
        limiter.undoLast("testuser");
        assertFalse(limiter.isLimited("testuser"));
        limiter.undoLast("testuser");
        assertEquals(0, limiter.trackedKeys());
        // a key that was never seen is fine too
        limiter.undoLast("nobody");
        assertEquals(0, limiter.trackedKeys());
    }

    @Test
    void successfulLoginResetsTheCount() {
        LoginRateLimiter limiter = new LoginRateLimiter(1, Duration.ofMinutes(15));
        limiter.record("testuser");
        assertTrue(limiter.isLimited("testuser"));

        limiter.reset("testuser");
        assertFalse(limiter.isLimited("testuser"));
    }

    @Test
    void lockoutWearsOffAfterTheWindow() throws InterruptedException {
        // tiny window so the test doesn't have to wait 15 minutes
        LoginRateLimiter limiter = new LoginRateLimiter(1, Duration.ofMillis(50));
        limiter.record("testuser");
        assertTrue(limiter.isLimited("testuser"));

        Thread.sleep(80);
        assertFalse(limiter.isLimited("testuser"));
    }

    @Test
    void keysNeverSeenArentLimitedAndCanBeReset() {
        LoginRateLimiter limiter = new LoginRateLimiter(1, Duration.ofMinutes(15));
        assertFalse(limiter.isLimited("ip:203.0.113.7"));
        // a correct login for someone with no failures just does nothing
        limiter.reset("ip:203.0.113.7");
        assertFalse(limiter.isLimited("ip:203.0.113.7"));
    }

    @Test
    void windowIsWhatWePassedIn() {
        LoginRateLimiter limiter = new LoginRateLimiter(10, Duration.ofMinutes(15));
        assertEquals(Duration.ofMinutes(15), limiter.window());
    }

    @Test
    void lotsOfDifferentKeysStillWork() {
        // goes past the cleanup threshold to make sure cleanup doesn't break anything
        LoginRateLimiter limiter = new LoginRateLimiter(1, Duration.ofMinutes(15));
        for (int i = 0; i < 10_050; i++) {
            limiter.record("email:user" + i + "@sru.edu");
        }
        assertTrue(limiter.isLimited("email:user10049@sru.edu"));
        assertFalse(limiter.isLimited("email:test@sru.edu"));
    }

    @Test
    void staleKeysAreSweptOutOnceTheWindowHasPassed() throws InterruptedException {
        LoginRateLimiter limiter = new LoginRateLimiter(1, Duration.ofSeconds(1));
        for (int i = 0; i < 10_050; i++) {
            limiter.record("ip:student" + i);
        }
        assertTrue(limiter.trackedKeys() >= 10_000);
        Thread.sleep(1_200);
        // the map hasn't doubled, but a whole window has gone by, so this sweeps the old ones
        limiter.record("ip:testuser");
        assertEquals(1, limiter.trackedKeys());
        assertTrue(limiter.isLimited("ip:testuser"));
        assertFalse(limiter.isLimited("ip:student5"));
    }

    @Test
    void manyLiveKeysDontMakeEveryAttemptSlow() {
        // None of these are stale, so a sweep frees nothing. It used to run on every record past
        // 10,000 keys, which took about 40 seconds for this loop; now it's well under one.
        LoginRateLimiter limiter = new LoginRateLimiter(2, Duration.ofHours(1));
        long start = System.nanoTime();
        for (int i = 0; i < 30_000; i++) {
            limiter.record("email:student" + i + "@sru.edu");
        }
        long millis = (System.nanoTime() - start) / 1_000_000;
        assertTrue(millis < 5_000, "30,000 records took " + millis + " ms");
        assertEquals(30_000, limiter.trackedKeys());
        // and the counts are all still there
        limiter.record("email:student7@sru.edu");
        assertTrue(limiter.isLimited("email:student7@sru.edu"));
        assertFalse(limiter.isLimited("email:student8@sru.edu"));
    }

    @Test
    void aKeyKeepsOnlyAsManyAttemptsAsItsLimit() {
        // A flood of record calls for one key used to keep every timestamp, so memory grew with
        // the flood. Only the newest 3 matter here, so three undos must be enough to clear it.
        LoginRateLimiter limiter = new LoginRateLimiter(3, Duration.ofMinutes(15));
        for (int i = 0; i < 1_000; i++) {
            limiter.record("ip:203.0.113.7");
        }
        assertTrue(limiter.isLimited("ip:203.0.113.7"));
        limiter.undoLast("ip:203.0.113.7");
        limiter.undoLast("ip:203.0.113.7");
        limiter.undoLast("ip:203.0.113.7");
        assertEquals(0, limiter.trackedKeys());
    }

    @Test
    void whenFullNewKeysAreRefusedButKnownKeysStillCount() {
        LoginRateLimiter limiter = new LoginRateLimiter(2, Duration.ofMinutes(15), 5);
        for (int i = 0; i < 5; i++) {
            assertTrue(limiter.tryRecord("email:student" + i + "@sru.edu"));
        }
        // fails closed: a key we can't track is treated as limited
        assertFalse(limiter.tryRecord("email:test@sru.edu"));
        assertTrue(limiter.isLimited("email:test@sru.edu"));
        limiter.record("email:test@sru.edu");
        assertEquals(5, limiter.trackedKeys());
        // keys already tracked carry on as normal
        assertTrue(limiter.tryRecord("email:student0@sru.edu"));
        assertFalse(limiter.tryRecord("email:student0@sru.edu"));
        assertFalse(limiter.isLimited("email:student1@sru.edu"));
    }

    @Test
    void aFullLimiterTakesNewKeysAgainOnceOldOnesExpire() throws InterruptedException {
        LoginRateLimiter limiter = new LoginRateLimiter(1, Duration.ofMillis(50), 3);
        for (int i = 0; i < 3; i++) {
            limiter.record("ip:student" + i);
        }
        assertFalse(limiter.tryRecord("ip:testuser"));
        // past the window, and past the one-second gap between sweeps while full
        Thread.sleep(1_100);
        assertTrue(limiter.tryRecord("ip:testuser"));
        assertEquals(1, limiter.trackedKeys());
    }
}
