package edu.cpsc488.brainfeed.flashcards;

import com.fasterxml.jackson.databind.JsonNode;
import edu.cpsc488.brainfeed.llm.Llm;
import edu.cpsc488.brainfeed.study.StudyGenerator;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

// A fake database, fake model and a "run it later" executor, so nothing real is needed.
class FlashcardGeneratorTest {

    static final String VIDEO = "video000001";
    static final long READING_ID = 7;
    static final String GOOD_REPLY = FlashcardParserTest.reply(FlashcardParserTest.SIX);

    // pretends to be the flashcard tables, videos and readings
    static class FakeRepository extends FlashcardRepository {
        Map<String, VideoInfo> videos = new ConcurrentHashMap<>();
        Map<Long, ReadingInfo> readings = new ConcurrentHashMap<>();
        Map<String, SavedSet> saved = new ConcurrentHashMap<>();
        long nextSetId = 1;
        List<Long> deleted = new ArrayList<>();
        List<String> savedKinds = new ArrayList<>();
        int writtenToday = 0;

        FakeRepository() {
            super(null);
            videos.put(VIDEO, new VideoInfo("What is Photosynthesis?", "Test Channel", "Biology", null));
            readings.put(READING_ID, new ReadingInfo("Photosynthesis", "Biology", "Plants turn light into sugar.", "Wikipedia"));
        }

        @Override
        Optional<SavedSet> find(FlashcardSource source) {
            return Optional.ofNullable(saved.get(source.key()));
        }

        @Override
        Optional<VideoInfo> videoInfo(String youtubeId) {
            return Optional.ofNullable(videos.get(youtubeId));
        }

        @Override
        Optional<ReadingInfo> reading(long readingId) {
            return Optional.ofNullable(readings.get(readingId));
        }

        @Override
        boolean save(FlashcardSource source, String sourceKind, String title, List<FlashcardParser.Card> cards, String model) {
            List<SavedCard> savedCards = new ArrayList<>();
            for (FlashcardParser.Card card : cards) {
                savedCards.add(new SavedCard(savedCards.size() + 1, card.front(), card.back()));
            }
            saved.put(source.key(), new SavedSet(nextSetId++, sourceKind, title, savedCards));
            savedKinds.add(sourceKind);
            writtenToday++;
            return true;
        }

        @Override
        boolean delete(long setId) {
            deleted.add(setId);
            return saved.values().removeIf(set -> set.id() == setId);
        }

        @Override
        int writtenInLastDay() {
            return writtenToday;
        }
    }

    // gives back the replies we line up, or throws an IOException we line up
    static class FakeLlm implements Llm {
        Deque<Object> replies = new ArrayDeque<>();
        List<String> prompts = new ArrayList<>();
        List<Integer> caps = new ArrayList<>();

        @Override
        public String model() {
            return "gemma4:e4b";
        }

        @Override
        public String chat(String system, String user, JsonNode schema, int maxReplyTokens) throws IOException {
            caps.add(maxReplyTokens);
            return chat(system, user, schema);
        }

        @Override
        public String chat(String system, String user, JsonNode schema) throws IOException {
            prompts.add(user);
            Object next = replies.isEmpty() ? GOOD_REPLY : replies.poll();
            if (next instanceof IOException e) {
                throw e;
            }
            return (String) next;
        }
    }

    // a clock we can move forward by hand
    static class FakeClock extends Clock {
        Instant now = Instant.parse("2026-12-04T12:00:00Z");

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    final FakeRepository repository = new FakeRepository();
    final FakeLlm llm = new FakeLlm();
    final FakeClock clock = new FakeClock();
    // jobs wait here until the test runs them, like the real worker thread would later
    final Deque<Runnable> jobs = new ArrayDeque<>();
    final AtomicInteger transcriptCalls = new AtomicInteger();
    Optional<String> transcript = Optional.empty();
    final StudyGenerator.Transcripts transcripts = id -> {
        transcriptCalls.incrementAndGet();
        return transcript;
    };
    final StudyGenerator.Descriptions descriptions = id -> Optional.of("Learn how leaves make sugar from light.");

    FlashcardGenerator generator(Llm model) {
        return new FlashcardGenerator(repository, model, transcripts, descriptions, jobs::add, clock);
    }

    void runJobs() {
        while (!jobs.isEmpty()) {
            jobs.poll().run();
        }
    }

    @Test
    void aNewVideoIsPendingThenReady() {
        FlashcardGenerator generator = generator(llm);
        assertEquals(FlashcardGenerator.Status.PENDING, generator.request(FlashcardSource.video(VIDEO), null).status());
        // asking again while it waits doesn't queue it twice
        assertEquals(FlashcardGenerator.Status.PENDING, generator.request(FlashcardSource.video(VIDEO), null).status());
        assertEquals(1, jobs.size());
        runJobs();
        FlashcardGenerator.Result ready = generator.request(FlashcardSource.video(VIDEO), null);
        assertEquals(FlashcardGenerator.Status.READY, ready.status());
        assertNotNull(ready.set());
        assertEquals(6, ready.set().cards().size());
        assertEquals("What is Photosynthesis?", ready.set().title());
        assertEquals(List.of(FlashcardPrompt.MAX_REPLY_TOKENS), llm.caps);
    }

    @Test
    void aVideoUsesItsTranscriptWhenItHasOne() {
        transcript = Optional.of("Plants use light, water and carbon dioxide.");
        FlashcardGenerator generator = generator(llm);
        generator.request(FlashcardSource.video(VIDEO), null);
        runJobs();
        assertEquals(List.of("transcript"), repository.savedKinds);
        assertTrue(llm.prompts.get(0).contains("Transcript: Plants use light"));
    }

    @Test
    void withoutCaptionsItUsesTheDescription() {
        FlashcardGenerator generator = generator(llm);
        generator.request(FlashcardSource.video(VIDEO), null);
        runJobs();
        assertEquals(List.of("description"), repository.savedKinds);
        assertTrue(llm.prompts.get(0).contains("Description: Learn how leaves make sugar"));
    }

    @Test
    void aVideoWhoseSummaryCameFromTheDescriptionDoesntAskForCaptionsAgain() {
        repository.videos.put(VIDEO, new FlashcardRepository.VideoInfo("T", "C", "Biology", "description"));
        transcript = Optional.of("would be used if asked");
        FlashcardGenerator generator = generator(llm);
        generator.request(FlashcardSource.video(VIDEO), null);
        runJobs();
        assertEquals(0, transcriptCalls.get());
        assertEquals(List.of("description"), repository.savedKinds);
    }

    @Test
    void aReadingIsWrittenFromItsText() {
        FlashcardGenerator generator = generator(llm);
        assertEquals(FlashcardGenerator.Status.PENDING, generator.request(FlashcardSource.reading(READING_ID), null).status());
        runJobs();
        assertEquals(List.of("reading"), repository.savedKinds);
        assertTrue(llm.prompts.get(0).contains("Kind: article"));
        assertTrue(llm.prompts.get(0).contains("Text: Plants turn light into sugar."));
        assertEquals(FlashcardGenerator.Status.READY, generator.request(FlashcardSource.reading(READING_ID), null).status());
    }

    @Test
    void unknownVideosAndHiddenReadingsAreNotFound() {
        FlashcardGenerator generator = generator(llm);
        assertEquals(FlashcardGenerator.Status.NOT_FOUND, generator.request(FlashcardSource.video("video000002"), null).status());
        assertEquals(FlashcardGenerator.Status.NOT_FOUND, generator.request(FlashcardSource.reading(99L), null).status());
        assertTrue(jobs.isEmpty());
    }

    @Test
    void aSavedSetForAReadingNobodyCanSeeIsntServed() {
        FlashcardGenerator generator = generator(llm);
        generator.request(FlashcardSource.reading(READING_ID), null);
        runJobs();
        // an admin hid the reading
        repository.readings.clear();
        assertEquals(FlashcardGenerator.Status.NOT_FOUND, generator.request(FlashcardSource.reading(READING_ID), null).status());
    }

    @Test
    void aReadingThatNowHoldsADifferentItemGetsANewSet() {
        FlashcardGenerator generator = generator(llm);
        generator.request(FlashcardSource.reading(READING_ID), null);
        runJobs();
        long firstSet = generator.request(FlashcardSource.reading(READING_ID), null).set().id();

        // a refresh changed only the text of the same page: the set stays
        repository.readings.put(READING_ID, new FlashcardRepository.ReadingInfo("Photosynthesis", "Biology",
                "Plants turn light, water and air into sugar.", "Wikipedia"));
        assertEquals(FlashcardGenerator.Status.READY, generator.request(FlashcardSource.reading(READING_ID), null).status());
        assertTrue(repository.deleted.isEmpty());

        // a refresh put another page in the row: the old set goes and a new one is written
        repository.readings.put(READING_ID, new FlashcardRepository.ReadingInfo("Cellular respiration", "Biology",
                "Cells turn sugar into energy.", "Wikipedia"));
        assertEquals(FlashcardGenerator.Status.PENDING, generator.request(FlashcardSource.reading(READING_ID), null).status());
        assertEquals(List.of(firstSet), repository.deleted);
        runJobs();
        FlashcardGenerator.Result fresh = generator.request(FlashcardSource.reading(READING_ID), null);
        assertEquals("Cellular respiration", fresh.set().title());
        assertTrue(llm.prompts.get(1).contains("Cells turn sugar into energy."));
    }

    @Test
    void videoSetsAreNeverReplacedForATitleChange() {
        FlashcardGenerator generator = generator(llm);
        generator.request(FlashcardSource.video(VIDEO), null);
        runJobs();
        repository.videos.put(VIDEO, new FlashcardRepository.VideoInfo("Renamed by the uploader", "Test Channel", "Biology", null));
        assertEquals(FlashcardGenerator.Status.READY, generator.request(FlashcardSource.video(VIDEO), null).status());
        assertTrue(repository.deleted.isEmpty());
    }

    @Test
    void withoutAModelSavedSetsAreStillServed() {
        FlashcardGenerator generator = generator(null);
        assertEquals(FlashcardGenerator.Status.UNAVAILABLE, generator.request(FlashcardSource.video(VIDEO), null).status());
        repository.save(FlashcardSource.video(VIDEO), "description", "T", List.of(new FlashcardParser.Card("a", "b")), "m");
        assertEquals(FlashcardGenerator.Status.READY, generator.request(FlashcardSource.video(VIDEO), null).status());
    }

    @Test
    void aBadReplyGetsOneMoreTryThenTheSourceIsLeftAloneForAWhile() {
        llm.replies.add("not json");
        llm.replies.add("{\"cards\": []}");
        FlashcardGenerator generator = generator(llm);
        generator.request(FlashcardSource.video(VIDEO), null);
        runJobs();
        assertEquals(2, llm.prompts.size());
        assertEquals(FlashcardGenerator.Status.UNAVAILABLE, generator.request(FlashcardSource.video(VIDEO), null).status());
        assertTrue(jobs.isEmpty());

        clock.now = clock.now.plus(FlashcardGenerator.RETRY_FAILED_AFTER).plusSeconds(1);
        assertEquals(FlashcardGenerator.Status.PENDING, generator.request(FlashcardSource.video(VIDEO), null).status());
        runJobs();
        assertEquals(FlashcardGenerator.Status.READY, generator.request(FlashcardSource.video(VIDEO), null).status());
    }

    @Test
    void theSecondTryCanSucceed() {
        llm.replies.add("not json");
        FlashcardGenerator generator = generator(llm);
        generator.request(FlashcardSource.video(VIDEO), null);
        runJobs();
        assertEquals(FlashcardGenerator.Status.READY, generator.request(FlashcardSource.video(VIDEO), null).status());
    }

    @Test
    void anOllamaErrorPausesNewWork() {
        llm.replies.add(new IOException("Ollama request failed"));
        FlashcardGenerator generator = generator(llm);
        generator.request(FlashcardSource.video(VIDEO), null);
        runJobs();
        assertEquals(FlashcardGenerator.Status.UNAVAILABLE, generator.request(FlashcardSource.video(VIDEO), null).status());
        clock.now = clock.now.plus(FlashcardGenerator.PAUSE_AFTER_ERROR).plusSeconds(1);
        assertEquals(FlashcardGenerator.Status.PENDING, generator.request(FlashcardSource.video(VIDEO), null).status());
    }

    @Test
    void theLineIsBounded() {
        FlashcardGenerator generator = generator(llm);
        for (int i = 0; i < FlashcardGenerator.MAX_QUEUE; i++) {
            repository.readings.put(100L + i, new FlashcardRepository.ReadingInfo("T" + i, "Biology", "Text " + i, "Wikipedia"));
            assertEquals(FlashcardGenerator.Status.PENDING, generator.request(FlashcardSource.reading(100L + i), null).status());
        }
        assertEquals(FlashcardGenerator.Status.BUSY, generator.request(FlashcardSource.video(VIDEO), null).status());
        runJobs();
        assertEquals(FlashcardGenerator.MAX_QUEUE, repository.writtenToday);
        // the line moved, so there's room again
        assertEquals(FlashcardGenerator.Status.PENDING, generator.request(FlashcardSource.video(VIDEO), null).status());
    }

    @Test
    void theDailyLimitStopsNewSets() {
        repository.writtenToday = FlashcardGenerator.DAILY_LIMIT;
        FlashcardGenerator generator = generator(llm);
        assertEquals(FlashcardGenerator.Status.UNAVAILABLE, generator.request(FlashcardSource.video(VIDEO), null).status());
        assertTrue(jobs.isEmpty());
    }

    @Test
    void oneIpCanOnlyStartSoManyNewSetsAnHour() {
        FlashcardGenerator generator = generator(llm);
        for (int i = 0; i < FlashcardGenerator.NEW_PER_IP_PER_HOUR; i++) {
            repository.readings.put(100L + i, new FlashcardRepository.ReadingInfo("T" + i, "Biology", "Text " + i, "Wikipedia"));
            assertEquals(FlashcardGenerator.Status.PENDING, generator.request(FlashcardSource.reading(100L + i), "203.0.113.5").status());
            // run each one right away so the queue limit isn't what stops us
            runJobs();
        }
        assertEquals(FlashcardGenerator.Status.BUSY, generator.request(FlashcardSource.video(VIDEO), "203.0.113.5").status());
        // someone else is fine, and saved sets are still served to the first IP
        assertEquals(FlashcardGenerator.Status.PENDING, generator.request(FlashcardSource.video(VIDEO), "198.51.100.7").status());
        assertEquals(FlashcardGenerator.Status.READY, generator.request(FlashcardSource.reading(100L), "203.0.113.5").status());
    }

    @Test
    void aShutDownWorkerDoesntLeaveTheSourcePendingForever() {
        FlashcardGenerator generator = new FlashcardGenerator(repository, llm, transcripts, descriptions, job -> {
            throw new RejectedExecutionException("shut down");
        }, clock);
        assertEquals(FlashcardGenerator.Status.UNAVAILABLE, generator.request(FlashcardSource.video(VIDEO), null).status());
        assertEquals(FlashcardGenerator.Status.UNAVAILABLE, generator.request(FlashcardSource.video(VIDEO), null).status());
    }

    @Test
    void aVideoBannedWhileWaitingIsSkipped() {
        FlashcardGenerator generator = generator(llm);
        generator.request(FlashcardSource.video(VIDEO), null);
        repository.videos.clear();
        runJobs();
        assertTrue(llm.prompts.isEmpty());
        assertTrue(repository.saved.isEmpty());
    }

    @Test
    void aLongTitleIsCutToFitAndPutOnOneLine() {
        FlashcardGenerator.Prompt prompt = new FlashcardGenerator.Prompt("x", "reading", "Line\none " + "a".repeat(400));
        assertTrue(prompt.title().startsWith("Line one "));
        assertEquals(FlashcardGenerator.MAX_TITLE, prompt.title().length());
        assertEquals("Untitled", new FlashcardGenerator.Prompt("x", "reading", " ").title());
        assertEquals(Duration.ofHours(6), FlashcardGenerator.RETRY_FAILED_AFTER);
    }
}
