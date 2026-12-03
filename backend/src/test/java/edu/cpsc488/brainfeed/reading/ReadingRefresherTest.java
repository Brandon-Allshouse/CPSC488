package edu.cpsc488.brainfeed.reading;

import edu.cpsc488.brainfeed.db.TestDatabase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

// Uses the real test database with a fake Wikipedia.
class ReadingRefresherTest {

    static final String TEXT = "Some opening text from the article that is long enough to be worth showing on a card.";

    ReadingRepository readings;
    List<String> asked;
    MutableClock clock;

    // A clock the test can move forward by hand, so "refresh after a week" runs instantly.
    static class MutableClock extends Clock {
        Instant now = Instant.parse("2026-11-30T12:00:00Z");

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }
    }

    @BeforeEach
    void setUp() {
        readings = new ReadingRepository(TestDatabase.get());
        TestDatabase.reset();
        asked = new ArrayList<>();
        clock = new MutableClock();
    }

    long rows() {
        return TestDatabase.number("SELECT count(*) FROM topic_readings");
    }

    @Test
    void savesWhatItFindsAndWhatItDoesnt() {
        ReadingRefresher refresher = new ReadingRefresher(readings, topic -> {
            asked.add(topic.name());
            return topic.name().equals("Math")
                    ? Optional.of(new WikipediaClient.Article(1, "Mathematics", TEXT))
                    : Optional.empty();
        }, clock);
        refresher.run();
        assertEquals(ReadingRefresher.TOPICS_PER_RUN, asked.size());
        assertEquals(ReadingRefresher.TOPICS_PER_RUN, rows());
        // the next run moves on to the next topics
        refresher.run();
        assertEquals(2 * ReadingRefresher.TOPICS_PER_RUN, rows());
    }

    @Test
    void slowsDownWhenWikipediaAsks() {
        int[] calls = {0};
        ReadingRefresher refresher = new ReadingRefresher(readings, topic -> {
            if (++calls[0] == 3) {
                throw new WikipediaClient.RateLimitedException(Duration.ofMinutes(5));
            }
            return Optional.empty();
        }, clock);
        refresher.run();
        assertEquals(2, rows());
        assertEquals(clock.now.plus(Duration.ofMinutes(5)), refresher.pausedUntil());

        // still paused: nothing is asked
        clock.now = clock.now.plus(Duration.ofMinutes(4));
        refresher.run();
        assertEquals(3, calls[0]);

        clock.now = clock.now.plus(Duration.ofMinutes(2));
        refresher.run();
        assertTrue(calls[0] > 3);
    }

    @Test
    void pausesAfterAnError() {
        int[] calls = {0};
        ReadingRefresher refresher = new ReadingRefresher(readings, topic -> {
            calls[0]++;
            throw new IOException("Wikipedia returned HTTP 500");
        }, clock);
        refresher.run();
        refresher.run();
        assertEquals(1, calls[0]);
        assertEquals(clock.now.plus(ReadingRefresher.PAUSE_AFTER_ERROR), refresher.pausedUntil());
    }

    @Test
    void aBugWithOneTopicDoesntBlockTheOthers() {
        List<Integer> seen = new ArrayList<>();
        ReadingRefresher refresher = new ReadingRefresher(readings, topic -> {
            seen.add(topic.id());
            if (seen.size() == 1) {
                throw new IllegalStateException("bug");
            }
            return Optional.of(new WikipediaClient.Article(topic.id(), topic.name(), TEXT));
        }, clock);
        refresher.run();
        // the rest of the run went on, and the broken topic was stored as a miss
        assertEquals(ReadingRefresher.TOPICS_PER_RUN, seen.size());
        assertEquals(ReadingRefresher.TOPICS_PER_RUN, rows());
        assertEquals(1, TestDatabase.number("SELECT count(*) FROM topic_readings WHERE page_id IS NULL AND topic_id = ?", seen.get(0)));
        // so the next run doesn't start with it again
        refresher.run();
        assertEquals(2 * ReadingRefresher.TOPICS_PER_RUN, Set.copyOf(seen).size());
    }

    @Test
    void aBugWhileRefreshingKeepsTheReadingItHad() {
        readings.save(2, new WikipediaClient.Article(5, "Mathematics", TEXT));
        TestDatabase.exec("UPDATE topic_readings SET refresh_requested = true, fetched_at = now() - interval '1 day'"
                + " WHERE topic_id = 2");
        List<Integer> seen = new ArrayList<>();
        ReadingRefresher refresher = new ReadingRefresher(readings, topic -> {
            seen.add(topic.id());
            if (topic.id() == 2) {
                throw new IllegalStateException("bug");
            }
            return Optional.empty();
        }, clock);
        refresher.run();
        // the admin's refresh came first and broke, but the old reading is still there
        assertEquals(2, seen.get(0));
        assertEquals(1, TestDatabase.number("SELECT count(*) FROM topic_readings WHERE topic_id = 2 AND page_id = 5"
                + " AND NOT refresh_requested AND fetched_at > now() - interval '1 minute'"));
    }
}
