package edu.cpsc488.brainfeed.reading;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Looks up Quick reads for topics in the background. App.java runs this once at startup and then
 * every few minutes, on its own thread.
 *
 * <p>Nothing a user does triggers a request to Wikipedia: the feed only reads what's stored. That
 * way nobody can use our server to flood Wikipedia (and get us blocked), and a slow Wikipedia can
 * never slow down the feed.
 */
public class ReadingRefresher implements Runnable {

    private static final Logger log = LoggerFactory.getLogger(ReadingRefresher.class);
    // With up to 2 requests a topic, 7 seconds apart (WikipediaClient.MIN_GAP), a run takes at
    // most about 5 minutes, inside the 10 minutes between runs.
    static final int TOPICS_PER_RUN = 20;
    // Anyone can edit Wikipedia, and a vandalized opening we stored stays until its refresh, so
    // this is kept short: ~150 articles a month is only a few requests a day.
    static final Duration REFRESH_FOUND = Duration.ofDays(30);
    // An article may have been written (or a redirect added) since.
    static final Duration RETRY_MISSING = Duration.ofDays(30);
    // when Wikipedia can't be reached or answers strangely
    static final Duration PAUSE_AFTER_ERROR = Duration.ofMinutes(15);

    /** Finds the article for a topic. WikipediaClient in production, a fake in tests. */
    interface Finder {
        Optional<WikipediaClient.Article> find(ReadingRepository.DueTopic topic) throws IOException, InterruptedException;
    }

    private final ReadingRepository readings;
    private final Finder finder;
    private final Clock clock;
    private volatile Instant pausedUntil = Instant.MIN;

    /** Topics with an article title set by hand are looked up by it, the rest by name and subject. */
    public ReadingRefresher(ReadingRepository readings, WikipediaClient wikipedia) {
        this(readings, topic -> topic.wikipediaTitle() != null
                ? wikipedia.findTitle(topic.wikipediaTitle())
                : wikipedia.find(topic.name(), topic.subjectName()), Clock.systemUTC());
    }

    /** Tests pass a fake finder and clock. */
    ReadingRefresher(ReadingRepository readings, Finder finder, Clock clock) {
        this.readings = readings;
        this.finder = finder;
        this.clock = clock;
    }

    /** One run: looks up to TOPICS_PER_RUN due topics, one at a time, unless paused after an error. */
    @Override
    public void run() {
        // Catch everything: a scheduled task that throws is quietly never run again.
        try {
            if (clock.instant().isBefore(pausedUntil)) {
                return;
            }
            List<ReadingRepository.DueTopic> due = readings.due(REFRESH_FOUND, RETRY_MISSING, TOPICS_PER_RUN);
            int found = 0;
            for (ReadingRepository.DueTopic topic : due) {
                Optional<WikipediaClient.Article> article;
                try {
                    article = finder.find(topic);
                    readings.save(topic.id(), article.orElse(null));
                } catch (RuntimeException e) {
                    // A bug with one topic (odd JSON, a CHECK the text breaks) mustn't stop the
                    // rest: never-looked-up topics come first, so it would be first again every
                    // run. It waits its 30 days like a miss, but a reading it already had stays.
                    log.error("Quick read lookup failed for topic {}", topic.id(), e);
                    markTried(topic.id());
                    continue;
                }
                if (article.isPresent()) {
                    found++;
                }
            }
            if (!due.isEmpty()) {
                log.info("Looked up Quick reads for {} topics, found {}", due.size(), found);
            }
        } catch (WikipediaClient.RateLimitedException e) {
            // Do what it asked. The topics not done yet are still due and come first next time.
            pausedUntil = clock.instant().plus(e.retryAfter());
            log.warn("Wikipedia asked us to slow down; Quick reads paused for {} seconds", e.retryAfter().toSeconds());
        } catch (IOException e) {
            pausedUntil = clock.instant().plus(PAUSE_AFTER_ERROR);
            log.warn("Quick reads stopped: {}", e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException e) {
            log.error("Quick reads refresh failed", e);
        }
    }

    /** Records a failed lookup so the topic waits its turn. A failure here is only logged. */
    private void markTried(int topicId) {
        try {
            readings.markTried(topicId);
        } catch (RuntimeException e) {
            log.error("Couldn't store the failed Quick read for topic {}", topicId, e);
        }
    }

    /** When lookups may start again after a 429 or an error. For tests. */
    Instant pausedUntil() {
        return pausedUntil;
    }
}
