package edu.cpsc488.brainfeed.auth;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Counts attempts per key (e.g. {@code "ip:1.2.3.4"} or {@code "email:a@b.co"}) over a sliding
 * time window, to slow down password guessing and sign-up spam. Use {@link #tryRecord}, which
 * checks and counts in one step. {@link #isLimited} followed by {@link #record} lets a burst of
 * parallel requests all pass before any is counted, so only use the pair under a lock of your
 * own, as {@link LoginThrottle} does.
 *
 * <p>Counts live in memory, so they reset when the backend restarts and aren't shared between
 * multiple backend instances. See "Known gaps" in SECURITY.md.
 *
 * <p>Memory is bounded twice over: a key never holds more than {@code maxAttempts} timestamps
 * (older ones can't change the answer), and at most {@link #MAX_KEYS} keys are tracked. When that
 * many are live, a key we haven't seen counts as limited (fails closed), since letting new keys
 * in unchecked is exactly what a flood of made-up emails or rotated IPv6 addresses would want.
 */
public class LoginRateLimiter {

    // Stale keys are swept out once this many are tracked.
    private static final int CLEANUP_THRESHOLD = 10_000;
    // Roughly 25 MB per limiter at a few hundred bytes a key; real traffic is far below this.
    static final int MAX_KEYS = 100_000;
    // While full, a new key triggers a sweep at most this often, so a flood can't make every
    // request pay for a pass over 100,000 keys.
    private static final Duration FULL_SWEEP_GAP = Duration.ofSeconds(1);

    private final int maxAttempts;
    private final Duration window;
    private final int maxKeys;
    private final ConcurrentHashMap<String, Deque<Instant>> attempts = new ConcurrentHashMap<>();
    // A sweep looks at every key, so it can't run on every record: with 10,000 keys still inside
    // the window, nothing gets removed and each request would pay for a full pass. The next sweep
    // waits until the map has doubled or a window has passed, which keeps the cost per record
    // constant on average.
    private volatile int sweepAtSize = CLEANUP_THRESHOLD;
    private volatile Instant lastSweep = Instant.now();
    private final AtomicBoolean sweeping = new AtomicBoolean();

    /** At most {@code maxAttempts} per key within any {@code window}. */
    public LoginRateLimiter(int maxAttempts, Duration window) {
        this(maxAttempts, window, MAX_KEYS);
    }

    /** For tests, with a small key cap. */
    LoginRateLimiter(int maxAttempts, Duration window, int maxKeys) {
        this.maxAttempts = maxAttempts;
        this.window = window;
        this.maxKeys = maxKeys;
    }

    /** How far back attempts are counted. */
    public Duration window() {
        return window;
    }

    /** True if {@code key} already used up its attempts in the current window. */
    public boolean isLimited(String key) {
        Deque<Instant> times = attempts.get(key);
        if (times == null) {
            return isFull();
        }
        synchronized (times) {
            prune(times);
            return times.size() >= maxAttempts;
        }
    }

    /** Counts an attempt. A new key is dropped while the limiter is full (it's limited anyway). */
    public void record(String key) {
        sweepIfDue();
        if (!attempts.containsKey(key) && isFull()) {
            return;
        }
        // compute runs atomically with the sweep's removal of this key, so an attempt can't land
        // in a list the sweep has just thrown away.
        attempts.compute(key, (k, times) -> {
            Deque<Instant> list = times == null ? new ArrayDeque<>() : times;
            synchronized (list) {
                prune(list);
                list.addLast(Instant.now());
                while (list.size() > maxAttempts) {
                    list.removeFirst();
                }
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
        if (!attempts.containsKey(key) && isFull()) {
            return false;
        }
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

    /**
     * True if no new key can be tracked, even after sweeping out stale ones. Several threads can
     * pass this at once, so the cap can be overshot by about the number of request threads.
     */
    private boolean isFull() {
        if (attempts.size() < maxKeys) {
            return false;
        }
        if (lastSweep.isBefore(Instant.now().minus(FULL_SWEEP_GAP))) {
            cleanup();
        }
        return attempts.size() >= maxKeys;
    }

    /**
     * Starts a sweep once the map is past the cleanup threshold and has either doubled since the
     * last sweep or gone a whole window without one (see {@code sweepAtSize}).
     */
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

    /** Removes keys whose attempts have all aged out of the window. Housekeeping only. */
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
