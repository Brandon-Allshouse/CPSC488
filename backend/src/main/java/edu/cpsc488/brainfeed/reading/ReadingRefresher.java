package edu.cpsc488.brainfeed.reading;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Looks up Quick reads for topics in the background, from each source in turn. App.java runs this
 * once at startup and then every few minutes, on its own thread.
 *
 * <p>Nothing a user does triggers a request to a source: the feed only reads what's stored. That
 * way nobody can use our server to flood Wikipedia or arXiv (and get us blocked), and a slow
 * source can never slow down the feed.
 */
public class ReadingRefresher implements Runnable {

    private static final Logger log = LoggerFactory.getLogger(ReadingRefresher.class);
    // A run looks up Source.topicsPerRun topics per source: 15 from Wikipedia (up to 3 requests
    // each: two to find the article, one for its picture) and 8 each from Wikibooks and
    // Wikiversity (up to 2 each), all 7 seconds apart on the shared Wikimedia pace, is about 9
    // minutes at worst and usually much less (most lookups take one or two requests); arXiv's 10
    // at 4 seconds apart and OpenAlex's 5 at 2 seconds apart add under a minute. Runs are
    // scheduled 10 minutes after the last one ends, so a long run never overlaps the next.
    static final int TOPICS_PER_RUN = Source.WIKIPEDIA.topicsPerRun();
    // Anyone can edit the wikis, and a vandalized opening we stored stays until its refresh, so
    // this is kept short: ~150 pages a month per source is only a few requests a day.
    static final Duration REFRESH_FOUND = Duration.ofDays(30);
    // A page may have been written (or a redirect added) since.
    static final Duration RETRY_MISSING = Duration.ofDays(30);
    // when a source can't be reached or answers strangely
    static final Duration PAUSE_AFTER_ERROR = Duration.ofMinutes(15);

    private final ReadingRepository readings;
    private final List<ReadingSource> sources;
    private final Clock clock;
    // Per site: the three wikis share one entry (Wikimedia's servers, one rate limit) and arXiv
    // has its own, so a 429 from one site never stops the other.
    private final Map<String, Instant> pausedUntil = new ConcurrentHashMap<>();

    /** The sources in the order they're asked each run. */
    public ReadingRefresher(ReadingRepository readings, List<ReadingSource> sources) {
        this(readings, sources, Clock.systemUTC());
    }

    /** Tests pass fake sources and a clock. */
    ReadingRefresher(ReadingRepository readings, List<ReadingSource> sources, Clock clock) {
        this.readings = readings;
        this.sources = List.copyOf(sources);
        this.clock = clock;
    }

    /** One run: each source looks up its due topics, one at a time, unless its site is paused. */
    @Override
    public void run() {
        for (ReadingSource source : sources) {
            if (Thread.currentThread().isInterrupted()) {
                return;
            }
            // Catch everything: a scheduled task that throws is quietly never run again, and one
            // source's trouble mustn't stop the others.
            try {
                runSource(source);
            } catch (RuntimeException e) {
                log.error("Quick reads refresh from {} failed", source.source().displayName(), e);
            }
        }
    }

    private void runSource(ReadingSource source) {
        Source which = source.source();
        if (clock.instant().isBefore(pausedUntil(which))) {
            return;
        }
        try {
            List<ReadingRepository.DueTopic> due = readings.due(which, REFRESH_FOUND, RETRY_MISSING, which.topicsPerRun());
            int found = 0;
            for (ReadingRepository.DueTopic topic : due) {
                Optional<ReadingSource.Found> read;
                try {
                    read = source.find(topic);
                    readings.save(topic.id(), which, read.orElse(null));
                } catch (RuntimeException e) {
                    // A bug with one topic (odd JSON, a CHECK the text breaks) mustn't stop the
                    // rest: never-looked-up topics come first, so it would be first again every
                    // run. It waits its 30 days like a miss, but a reading it already had stays.
                    log.error("Quick read lookup from {} failed for topic {}", which.displayName(), topic.id(), e);
                    markTried(topic.id(), which);
                    continue;
                }
                if (read.isPresent()) {
                    found++;
                }
            }
            if (!due.isEmpty()) {
                log.info("Looked up {} Quick reads for {} topics, found {}", which.displayName(), due.size(), found);
            }
        } catch (SourceHttp.RateLimitedException e) {
            // Do what it asked. The topics not done yet are still due and come first next time.
            pause(which, e.retryAfter());
            log.warn("{} asked us to slow down; its Quick reads paused for {} seconds", which.displayName(),
                    e.retryAfter().toSeconds());
        } catch (IOException e) {
            pause(which, PAUSE_AFTER_ERROR);
            log.warn("Quick reads from {} stopped: {}", which.displayName(), e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // the three wikis are one site as far as pausing goes
    private static String site(Source source) {
        return source.wikimedia() ? "wikimedia" : source.id();
    }

    private void pause(Source source, Duration wait) {
        pausedUntil.put(site(source), clock.instant().plus(wait));
    }

    /** Records a failed lookup so the topic waits its turn. A failure here is only logged. */
    private void markTried(int topicId, Source source) {
        try {
            readings.markTried(topicId, source);
        } catch (RuntimeException e) {
            log.error("Couldn't store the failed Quick read for topic {}", topicId, e);
        }
    }

    /** When lookups from this source's site may start again after a 429 or an error. For tests. */
    Instant pausedUntil(Source source) {
        return pausedUntil.getOrDefault(site(source), Instant.MIN);
    }
}
