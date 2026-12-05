package edu.cpsc488.brainfeed.flashcards;

import edu.cpsc488.brainfeed.llm.Llm;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Writes flashcard sets from Quick reads in the background, so the feed's Flashcards cards have
 * something to show the moment the feed loads. Nobody's request starts this work, so guests can't
 * cause any of it (OWASP LLM10).
 *
 * <p>Each run (App schedules one every {@link #RUN_EVERY}) takes up to {@link #PER_RUN} readings
 * that have no set, or a stale one (the row now holds another page or paper): readings of topics
 * someone picked first. They're written one at a time on the summaries' worker thread, and the
 * next one is only handed to it when the last is done. Ollama answers one request at a time, so
 * this way a summary someone is waiting for is never stuck behind more than one set, and the model
 * never gets two of our requests at once. At most {@link #DAILY_LIMIT} a day (counted in the
 * database, plus the readings the model failed on); a reading the model failed on twice is left
 * alone for {@link #RETRY_FAILED_AFTER}, and an Ollama error ends the run.
 */
public class FlashcardWriter implements Runnable {

    private static final Logger log = LoggerFactory.getLogger(FlashcardWriter.class);

    // How often a run starts. A run of PER_RUN sets takes a few minutes on a laptop CPU.
    public static final Duration RUN_EVERY = Duration.ofMinutes(10);
    // Wait this long after startup, so the model warm-up and the first summaries go first.
    public static final Duration FIRST_RUN_AFTER = Duration.ofMinutes(2);
    // About 10 s of model time each (docs/ai-features.md), so a run is a couple of minutes of work.
    static final int PER_RUN = 10;
    // Summaries come first in the product and share the model; this keeps sets to a small share.
    static final int DAILY_LIMIT = 200;
    // One more try after a reply the parser refuses usually works.
    static final int ATTEMPTS = 2;
    // A reading the model failed on twice probably has too little in it. Try again much later.
    static final Duration RETRY_FAILED_AFTER = Duration.ofHours(6);
    // Readings asked for per run, so failed ones can be skipped and still leave PER_RUN to write.
    static final int CANDIDATES = 50;

    private final FlashcardRepository repository;
    private final Llm llm;
    private final Executor executor;
    private final Clock clock;
    // A run's readings are still being written; the next scheduled run waits for them.
    private final AtomicBoolean running = new AtomicBoolean();
    // Readings the model failed on, until when they're left alone. Expired entries are dropped each
    // time one is added, so it holds at most a day or so of failures.
    private final Map<Long, Instant> failedUntil = new ConcurrentHashMap<>();
    // Guarded by itself. When each failed reading was given up, oldest first, so failures count
    // toward DAILY_LIMIT like saved sets do.
    private final Deque<Instant> failures = new ArrayDeque<>();

    /**
     * llm is null when OLLAMA_URL isn't set: nothing is written, and saved sets are still shown.
     * executor should be the summaries' one-thread worker (see the class comment).
     */
    public FlashcardWriter(FlashcardRepository repository, Llm llm, Executor executor) {
        this(repository, llm, executor, Clock.systemUTC());
    }

    /** For tests: a fixed clock. */
    FlashcardWriter(FlashcardRepository repository, Llm llm, Executor executor, Clock clock) {
        this.repository = repository;
        this.llm = llm;
        this.executor = executor;
        this.clock = clock;
    }

    /**
     * One run: picks this run's readings and hands the first to the worker. Does nothing while the
     * last run's readings are still being written. Never throws, so the schedule keeps going.
     */
    @Override
    public void run() {
        if (llm == null || !running.compareAndSet(false, true)) {
            return;
        }
        try {
            int budget = Math.min(PER_RUN, DAILY_LIMIT - usedToday());
            Deque<FlashcardRepository.ReadingToWrite> batch = new ArrayDeque<>();
            Instant now = clock.instant();
            for (FlashcardRepository.ReadingToWrite reading : repository.due(CANDIDATES)) {
                if (batch.size() >= budget) {
                    break;
                }
                Instant failed = failedUntil.get(reading.readingId());
                if (failed == null || !now.isBefore(failed)) {
                    batch.add(reading);
                }
            }
            if (batch.isEmpty()) {
                running.set(false);
                return;
            }
            handOver(batch);
        } catch (RuntimeException e) {
            // a database error; try again next run
            running.set(false);
            log.error("Picking readings for flashcards failed", e);
        }
    }

    /** True while a run's readings are being written. For tests. */
    boolean isRunning() {
        return running.get();
    }

    /** Hands the next reading to the worker, or ends the run when there are none left. */
    private void handOver(Deque<FlashcardRepository.ReadingToWrite> batch) {
        FlashcardRepository.ReadingToWrite next = batch.poll();
        if (next == null) {
            running.set(false);
            return;
        }
        try {
            executor.execute(() -> {
                boolean keepGoing = true;
                try {
                    keepGoing = write(next);
                } catch (RuntimeException e) {
                    // a database error; don't let it kill the worker thread, which summaries use too
                    log.error("Writing flashcards for reading {} failed", next.readingId(), e);
                } finally {
                    if (keepGoing) {
                        handOver(batch);
                    } else {
                        running.set(false);
                    }
                }
            });
        } catch (RejectedExecutionException e) {
            // the worker is shutting down
            running.set(false);
        }
    }

    /**
     * Writes and saves one reading's set. Returns false after an Ollama error (it's down or still
     * downloading the model), which ends the run: the next one tries again.
     */
    private boolean write(FlashcardRepository.ReadingToWrite reading) {
        long start = System.nanoTime();
        String prompt = FlashcardPrompt.withReading(reading.title(), reading.topic(), reading.sourceName(),
                reading.text());
        try {
            Optional<Integer> attempt = askAndSave(reading, prompt);
            if (attempt.isPresent()) {
                log.info("Wrote flashcards for reading {} in {} ms (attempt {})", reading.readingId(),
                        TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start), attempt.get());
            } else {
                giveUp(reading.readingId());
            }
            return true;
        } catch (IOException e) {
            log.warn("Flashcards paused until the next run: {}", e.getMessage());
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** Asks the model up to ATTEMPTS times and saves the first usable reply. Returns which attempt worked. */
    private Optional<Integer> askAndSave(FlashcardRepository.ReadingToWrite reading, String prompt)
            throws IOException, InterruptedException {
        for (int attempt = 1; attempt <= ATTEMPTS; attempt++) {
            Optional<List<FlashcardParser.Card>> cards = FlashcardParser.parse(llm.chat(
                    FlashcardPrompt.SYSTEM, prompt, FlashcardPrompt.SCHEMA, FlashcardPrompt.MAX_REPLY_TOKENS));
            if (cards.isPresent()) {
                // false if the reading was refreshed or removed meanwhile; the next run sees it again
                repository.save(reading.readingId(), reading.title(), cards.get(), llm.model());
                return Optional.of(attempt);
            }
        }
        return Optional.empty();
    }

    /** Every try failed: leave the reading alone for a while, and count the model time spent. */
    private void giveUp(long readingId) {
        Instant now = clock.instant();
        failedUntil.values().removeIf(until -> !now.isBefore(until));
        failedUntil.put(readingId, now.plus(RETRY_FAILED_AFTER));
        synchronized (failures) {
            failures.addLast(now);
        }
        log.warn("The model didn't write usable flashcards for reading {}", readingId);
    }

    /** Sets written in the last 24 hours (counted in the database) plus the readings given up on. */
    private int usedToday() {
        Instant dayAgo = clock.instant().minus(Duration.ofDays(1));
        int failed;
        synchronized (failures) {
            while (!failures.isEmpty() && !failures.peekFirst().isAfter(dayAgo)) {
                failures.pollFirst();
            }
            failed = failures.size();
        }
        return repository.writtenInLastDay() + failed;
    }
}
