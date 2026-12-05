package edu.cpsc488.brainfeed.flashcards;

import edu.cpsc488.brainfeed.ClientIp;
import edu.cpsc488.brainfeed.auth.LoginRateLimiter;
import edu.cpsc488.brainfeed.llm.Llm;
import edu.cpsc488.brainfeed.llm.UntrustedText;
import edu.cpsc488.brainfeed.study.StudyGenerator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

/**
 * Writes the flashcards for a video or a Quick read with the LLM, once, then serves the saved set
 * to everyone after that, the same way {@link StudyGenerator} does summaries.
 *
 * <p>Sets are only written when someone asks (no prefetch): opening the Flashcards section is a
 * choice, unlike pressing play. Waiting sources are kept in a first-come line.
 *
 * <p>Ollama answers one request at a time on a CPU, so App gives this the same one-thread worker
 * as the summaries: a flashcard set and a summary are never written at the same time, and each
 * just takes its turn. Anyone (even a guest) can cause this work, so it's kept in check (OWASP
 * LLM10): one source at a time, at most {@link #MAX_QUEUE} waiting, each source only once, at most
 * {@link #DAILY_LIMIT} a day (counted in the database, plus the ones the model failed on), and at
 * most {@link #NEW_PER_IP_PER_HOUR} new ones per IP an hour. Only videos in our database and
 * readings people can see can be written from.
 */
public class FlashcardGenerator {

    private static final Logger log = LoggerFactory.getLogger(FlashcardGenerator.class);

    // Smaller than the summary line (20): sets are asked for one at a time by people reading, and
    // they share the worker with summaries, so a long line would mostly be waiting behind them.
    static final int MAX_QUEUE = 10;
    // Well under the summaries' 500, since both share one model and summaries come first in the
    // product. A set is about as much model time as a summary (docs/ai-features.md).
    static final int DAILY_LIMIT = 200;
    // One more try after a reply the parser refuses usually works.
    static final int ATTEMPTS = 2;
    // If Ollama is down or still downloading the model, don't keep queueing work for it.
    static final Duration PAUSE_AFTER_ERROR = Duration.ofMinutes(1);
    // A source the model failed on twice probably has too little in it. Try again much later.
    static final Duration RETRY_FAILED_AFTER = Duration.ofHours(6);
    // Far more sets than one person studies in an hour; it takes 10 IPs to use up a day's limit.
    static final int NEW_PER_IP_PER_HOUR = 20;

    /** What {@link #request} found. Sent to the frontend in lowercase. */
    public enum Status {
        /** set is filled in */
        READY,
        /** being written now; ask again in a few seconds */
        PENDING,
        /** too many waiting, or this IP started too many; ask again in a minute */
        BUSY,
        /** the LLM is off, down, over its daily limit, or failed on this source */
        UNAVAILABLE,
        /** no such video, or no reading people can see */
        NOT_FOUND
    }

    /** The status, plus the saved set when it's READY (null otherwise). */
    public record Result(Status status, FlashcardRepository.SavedSet set) {
        static Result of(Status status) {
            return new Result(status, null);
        }
    }

    private final FlashcardRepository repository;
    private final Llm llm;
    private final StudyGenerator.Transcripts transcripts;
    private final StudyGenerator.Descriptions descriptions;
    private final Executor executor;
    private final Clock clock;
    // Guarded by itself. Every source waiting or being written, in the order asked, so each is
    // only queued once.
    private final Map<String, FlashcardSource> queued = new LinkedHashMap<>();
    // Sources the model failed on, until when they're left alone.
    private final Map<String, Instant> failedUntil = new ConcurrentHashMap<>();
    // Guarded by itself. When each source was given up on, oldest first, so failures count toward
    // DAILY_LIMIT like saved sets do.
    private final Deque<Instant> failures = new ArrayDeque<>();
    private volatile Instant pausedUntil = Instant.MIN;
    private final LoginRateLimiter newPerIp = new LoginRateLimiter(NEW_PER_IP_PER_HOUR, Duration.ofHours(1));

    /**
     * llm is null when OLLAMA_URL isn't set: saved sets are still served, nothing new is written.
     * The executor should run one task at a time (App passes the summary writer's).
     */
    public FlashcardGenerator(FlashcardRepository repository, Llm llm, StudyGenerator.Transcripts transcripts,
                              StudyGenerator.Descriptions descriptions, Executor executor) {
        this(repository, llm, transcripts, descriptions, executor, Clock.systemUTC());
    }

    /** For tests: a fixed clock. */
    FlashcardGenerator(FlashcardRepository repository, Llm llm, StudyGenerator.Transcripts transcripts,
                       StudyGenerator.Descriptions descriptions, Executor executor, Clock clock) {
        this.repository = repository;
        this.llm = llm;
        this.transcripts = transcripts;
        this.descriptions = descriptions;
        this.executor = executor;
        this.clock = clock;
    }

    /**
     * Returns the saved set, or starts writing it in the background and says so. The source is
     * checked first, so a set for a banned video or a hidden reading is never served.
     *
     * <p>A reading's row is updated in place by every refresh, so it can come to hold a different
     * page or paper than the one its set was written from. A set whose title no longer matches the
     * reading's is deleted (with everyone's saved copies, which were about the old item) and a new
     * one is written. Small edits to the same page's text keep the set, so people's decks aren't
     * emptied every time a wiki page is touched up; an admin can still have a set rewritten.
     *
     * @param ip who is asking, for the per-IP limit on new sets. Null skips it.
     */
    public Result request(FlashcardSource source, String ip) {
        Optional<String> currentTitle = currentTitle(source);
        if (currentTitle.isEmpty()) {
            return Result.of(Status.NOT_FOUND);
        }
        Optional<FlashcardRepository.SavedSet> saved = repository.find(source);
        if (saved.isPresent() && !source.isVideo() && !saved.get().title().equals(Prompt.cleanTitle(currentTitle.get()))) {
            repository.delete(saved.get().id());
            log.info("Deleted the flashcards for {}: the reading now holds a different item", source.key());
            saved = Optional.empty();
        }
        if (saved.isPresent()) {
            return new Result(Status.READY, saved.get());
        }
        if (isQueued(source)) {
            return Result.of(Status.PENDING);
        }
        Instant now = clock.instant();
        Instant failed = failedUntil.get(source.key());
        if (failed != null && now.isBefore(failed)) {
            return Result.of(Status.UNAVAILABLE);
        }
        if (llm == null || now.isBefore(pausedUntil) || usedToday() >= DAILY_LIMIT) {
            return Result.of(Status.UNAVAILABLE);
        }
        String ipKey = ip == null ? null : "ip:" + ClientIp.limitKey(ip);
        // checked and counted in one step, then given back if nothing was queued
        if (ipKey != null && !newPerIp.tryRecord(ipKey)) {
            return Result.of(Status.BUSY);
        }
        Status status = enqueue(source);
        if (status != Status.PENDING && ipKey != null) {
            newPerIp.undoLast(ipKey);
        }
        return Result.of(status);
    }

    /** The title of the video, or of the reading people can see, to write from. Empty if there's none. */
    private Optional<String> currentTitle(FlashcardSource source) {
        return source.isVideo()
                ? repository.videoInfo(source.youtubeId()).map(FlashcardRepository.VideoInfo::title)
                : repository.reading(source.readingId()).map(FlashcardRepository.ReadingInfo::title);
    }

    private boolean isQueued(FlashcardSource source) {
        synchronized (queued) {
            return queued.containsKey(source.key());
        }
    }

    /** Puts the source in line and hands the worker one more turn. PENDING if it was added. */
    private Status enqueue(FlashcardSource source) {
        // synchronized so two requests can't both see 9 waiting and make it 11
        synchronized (queued) {
            if (queued.containsKey(source.key())) {
                return Status.PENDING;
            }
            if (queued.size() >= MAX_QUEUE) {
                return Status.BUSY;
            }
            queued.put(source.key(), source);
        }
        try {
            executor.execute(this::writeNext);
        } catch (RejectedExecutionException e) {
            // The worker is shutting down. Un-queue it, or it would say PENDING forever.
            synchronized (queued) {
                queued.remove(source.key());
            }
            log.warn("Couldn't queue flashcards for {}: the worker is shut down", source.key());
            return Status.UNAVAILABLE;
        }
        return Status.PENDING;
    }

    /** One turn of the worker: writes the source that has waited longest. */
    private void writeNext() {
        FlashcardSource source;
        synchronized (queued) {
            source = queued.values().stream().findFirst().orElse(null);
        }
        if (source == null) {
            return;
        }
        try {
            write(source);
        } catch (RuntimeException e) {
            // a database error; don't let it kill the worker thread, which summaries use too
            log.error("Writing flashcards for {} failed", source.key(), e);
        } finally {
            synchronized (queued) {
                queued.remove(source.key());
            }
        }
    }

    /** What one source's prompt is built from: the user message, the stored source kind and the title. */
    record Prompt(String userMessage, String sourceKind, String title) {
        /** The title on one line and within flashcard_sets' 300 characters: it came from YouTube or Wikipedia. */
        Prompt {
            title = cleanTitle(title);
        }

        /** The title as it's stored in flashcard_sets, so a saved set's title can be compared with it. */
        static String cleanTitle(String title) {
            String line = UntrustedText.oneLine(title == null ? "" : title);
            return line.isEmpty() ? "Untitled" : line.substring(0, Math.min(line.length(), MAX_TITLE));
        }
    }

    // flashcard_sets.title
    static final int MAX_TITLE = 300;

    /** Writes and saves one source's set. */
    private void write(FlashcardSource source) {
        try {
            // written while it waited, or asked for twice across a restart
            if (repository.find(source).isPresent() || clock.instant().isBefore(pausedUntil)) {
                return;
            }
            long start = System.nanoTime();
            Optional<Prompt> prompt = prompt(source);
            if (prompt.isEmpty()) {
                // the video was banned or the reading hidden while it waited
                return;
            }
            Optional<Integer> attempt = askAndSave(source, prompt.get());
            if (attempt.isPresent()) {
                log.info("Wrote flashcards for {} in {} ms (attempt {}, from the {})", source.key(),
                        TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start), attempt.get(),
                        prompt.get().sourceKind());
            } else {
                giveUp(source);
            }
        } catch (IOException e) {
            pausedUntil = clock.instant().plus(PAUSE_AFTER_ERROR);
            log.warn("Flashcards paused: {}", e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * The prompt for a source, looked up again now since it may have waited. A video uses its
     * transcript when it has one, else its description; one whose summary was already written from
     * the description has no usable captions, so YouTube isn't asked for them again.
     */
    Optional<Prompt> prompt(FlashcardSource source) {
        if (!source.isVideo()) {
            return repository.reading(source.readingId()).map(reading -> new Prompt(
                    FlashcardPrompt.withReading(reading.title(), reading.topic(), reading.sourceName(), reading.text()),
                    FlashcardRepository.READING, reading.title()));
        }
        Optional<FlashcardRepository.VideoInfo> found = repository.videoInfo(source.youtubeId());
        if (found.isEmpty()) {
            return Optional.empty();
        }
        FlashcardRepository.VideoInfo info = found.get();
        FlashcardPrompt.Video video = new FlashcardPrompt.Video(info.title(), info.channel(), info.topic());
        Optional<String> transcript = FlashcardRepository.DESCRIPTION.equals(info.studySource())
                ? Optional.empty()
                : transcript(source.youtubeId());
        if (transcript.isPresent()) {
            return Optional.of(new Prompt(FlashcardPrompt.withTranscript(video, transcript.get()),
                    FlashcardRepository.TRANSCRIPT, info.title()));
        }
        String description = descriptions.describe(source.youtubeId()).orElse("");
        return Optional.of(new Prompt(FlashcardPrompt.withDescription(video, description),
                FlashcardRepository.DESCRIPTION, info.title()));
    }

    // A bug in the transcript code shouldn't cost the video its cards; the description still works.
    private Optional<String> transcript(String youtubeId) {
        try {
            return transcripts.transcript(youtubeId);
        } catch (RuntimeException e) {
            log.warn("Getting the transcript for video {} failed", youtubeId, e);
            return Optional.empty();
        }
    }

    /** Asks the model up to ATTEMPTS times and saves the first usable reply. Returns which attempt worked. */
    private Optional<Integer> askAndSave(FlashcardSource source, Prompt prompt) throws IOException, InterruptedException {
        for (int attempt = 1; attempt <= ATTEMPTS; attempt++) {
            Optional<List<FlashcardParser.Card>> cards = FlashcardParser.parse(llm.chat(
                    FlashcardPrompt.SYSTEM, prompt.userMessage(), FlashcardPrompt.SCHEMA, FlashcardPrompt.MAX_REPLY_TOKENS));
            if (cards.isPresent()) {
                repository.save(source, prompt.sourceKind(), prompt.title(), cards.get(), llm.model());
                return Optional.of(attempt);
            }
        }
        return Optional.empty();
    }

    /** Every try failed: leave the source alone for a while, and count the model time spent. */
    private void giveUp(FlashcardSource source) {
        Instant now = clock.instant();
        failedUntil.values().removeIf(until -> !now.isBefore(until));
        failedUntil.put(source.key(), now.plus(RETRY_FAILED_AFTER));
        synchronized (failures) {
            failures.addLast(now);
        }
        log.warn("The model didn't write usable flashcards for {}", source.key());
    }

    /** Sets written in the last 24 hours (counted in the database) plus the ones given up on. */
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
