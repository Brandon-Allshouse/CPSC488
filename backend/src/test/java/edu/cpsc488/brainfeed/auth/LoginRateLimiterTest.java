package edu.cpsc488.brainfeed.auth;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
}
