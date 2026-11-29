package edu.cpsc488.brainfeed.auth;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Counts attempts per key (e.g. {@code "ip:1.2.3.4"} or {@code "email:a@b.co"}) over a sliding
 * time window, to slow down password guessing and sign-up spam. Usage: {@link #tryRecord} when
 * every attempt counts, or {@link #isLimited} before the action and {@link #record} afterwards
 * when only some do (for logins, only failed ones).
 *
 * <p>Counts live in memory, so they reset when the backend restarts and aren't shared between
 * multiple backend instances. See "Known gaps" in SECURITY.md.
 */
public class LoginRateLimiter {

    // An attacker could send attempts for millions of different emails to fill up memory. Once
    // this many keys are tracked, stale ones are swept out before new ones are added.
    private static final int CLEANUP_THRESHOLD = 10_000;

    private final int maxAttempts;
    private final Duration window;
    private final ConcurrentHashMap<String, Deque<Instant>> attempts = new ConcurrentHashMap<>();
    // A sweep looks at every key, so it can't run on every record: with 10,000 keys still inside
    // the window, nothing gets removed and each request paid for a full pass (1.4 ms each at
    // 30,000 keys). Now the next sweep waits until the map has doubled or a window has passed,
    // which keeps the cost per record constant on average.
    private volatile int sweepAtSize = CLEANUP_THRESHOLD;
    private volatile Instant lastSweep = Instant.now();
    private final AtomicBoolean sweeping = new AtomicBoolean();

    public LoginRateLimiter(int maxAttempts, Duration window) {
        this.maxAttempts = maxAttempts;
        this.window = window;
    }

    /** How far back attempts are counted. */
    public Duration window() {
        return window;
    }

    /** True if {@code key} already used up its attempts in the current window. */
    public boolean isLimited(String key) {
        Deque<Instant> times = attempts.get(key);
        if (times == null) {
            return false;
        }
        synchronized (times) {
            prune(times);
            return times.size() >= maxAttempts;
        }
    }

    public void record(String key) {
        sweepIfDue();
        // compute runs atomically with the sweep's removal of this key, so an attempt can't land
        // in a list the sweep has just thrown away.
        attempts.compute(key, (k, times) -> {
            Deque<Instant> list = times == null ? new ArrayDeque<>() : times;
            synchronized (list) {
                prune(list);
                list.addLast(Instant.now());
            }
            return list;
        });
    }

    /**
     * Checks and counts in one step: counts this attempt and returns true if {@code key} still had
     * one left, otherwise counts nothing and returns false. Calling {@link #isLimited} and then
     * {@link #record} leaves a gap where a burst of parallel requests can all pass the check
     * before any of them is counted.
     */
    public boolean tryRecord(String key) {
        sweepIfDue();
        boolean[] allowed = new boolean[1];
        // compute holds this key's lock, so two calls for one key can't both take the last attempt
        attempts.compute(key, (k, times) -> {
            Deque<Instant> list = times == null ? new ArrayDeque<>() : times;
            synchronized (list) {
                prune(list);
                if (list.size() < maxAttempts) {
                    list.addLast(Instant.now());
                    allowed[0] = true;
                }
                return list.isEmpty() ? null : list;
            }
        });
        return allowed[0];
    }

    /** Takes back the newest attempt for {@code key}, for one counted up front that turned out fine. */
    public void undoLast(String key) {
        attempts.computeIfPresent(key, (k, times) -> {
            synchronized (times) {
                times.pollLast();
                return times.isEmpty() ? null : times;
            }
        });
    }

    /** Forgets every attempt for {@code key}, e.g. after a correct password. */
    public void reset(String key) {
        attempts.remove(key);
    }

    /** How many keys are being tracked. For tests. */
    int trackedKeys() {
        return attempts.size();
    }

    private void sweepIfDue() {
        int size = attempts.size();
        if (size > CLEANUP_THRESHOLD
                && (size > sweepAtSize || lastSweep.isBefore(Instant.now().minus(window)))) {
            cleanup();
        }
    }

    /** Drops timestamps older than the window. Callers must hold the deque's lock. */
    private void prune(Deque<Instant> times) {
        Instant cutoff = Instant.now().minus(window);
        while (!times.isEmpty() && times.peekFirst().isBefore(cutoff)) {
            times.removeFirst();
        }
    }

    private void cleanup() {
        // One sweep at a time; anyone else carries on, since the sweep is only housekeeping.
        if (!sweeping.compareAndSet(false, true)) {
            return;
        }
        try {
            for (String key : attempts.keySet()) {
                attempts.computeIfPresent(key, (k, times) -> {
                    synchronized (times) {
                        prune(times);
                        return times.isEmpty() ? null : times;
                    }
                });
            }
            sweepAtSize = Math.max(CLEANUP_THRESHOLD, attempts.size() * 2);
            lastSweep = Instant.now();
        } finally {
            sweeping.set(false);
        }
    }
}
