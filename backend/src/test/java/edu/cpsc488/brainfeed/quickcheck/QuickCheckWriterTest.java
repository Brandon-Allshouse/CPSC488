package edu.cpsc488.brainfeed.quickcheck;

import com.fasterxml.jackson.databind.JsonNode;
import edu.cpsc488.brainfeed.flashcards.FlashcardWriter;
import edu.cpsc488.brainfeed.llm.Llm;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.RejectedExecutionException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

// A fake database, fake model and a "run it later" executor, so nothing real is needed.
class QuickCheckWriterTest {

    static final String GOOD_REPLY = QuickCheckParserTest.GOOD;

    // pretends to be the readings and the Quick check tables
    static class FakeRepository extends QuickCheckRepository {
        List<ReadingToWrite> due = new ArrayList<>();
        List<Long> saved = new ArrayList<>();
        List<String> savedTitles = new ArrayList<>();
        List<List<QuickCheckParser.Question>> savedQuestions = new ArrayList<>();
        int writtenToday = 0;
        int dueCalls = 0;
        boolean failDue = false;

        FakeRepository() {
            super(null);
        }

        void addDue(long readingId) {
            due.add(new ReadingToWrite(readingId, "Reading " + readingId, "Biology", "Plants turn light into sugar.",
                    "Wikipedia"));
        }

        @Override
        List<ReadingToWrite> due(int limit) {
            dueCalls++;
            if (failDue) {
                throw new RuntimeException("database down");
            }
            // what's written is no longer due, like the real query
            return due.stream().filter(r -> !saved.contains(r.readingId())).limit(limit).toList();
        }

        @Override
        boolean save(long readingId, String title, List<QuickCheckParser.Question> questions, String model) {
            saved.add(readingId);
            savedQuestions.add(questions);
            savedTitles.add(title);
            writtenToday++;
            return true;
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
        List<String> systems = new ArrayList<>();

        @Override
        public String model() {
            return "gemma4:e4b";
        }

        @Override
        public String chat(String system, String user, JsonNode schema) throws IOException {
            prompts.add(user);
            systems.add(system);
            Object next = replies.isEmpty() ? GOOD_REPLY : replies.poll();
            if (next instanceof IOException e) {
                throw e;
            }
            return (String) next;
        }
    }

    // a clock we can move forward by hand
    static class FakeClock extends Clock {
        Instant now = Instant.parse("2026-12-05T12:00:00Z");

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
    // jobs wait here until the test runs them, like the shared worker thread would later
    final Deque<Runnable> jobs = new ArrayDeque<>();
    final QuickCheckWriter writer = new QuickCheckWriter(repository, llm, jobs::add, clock);

    /** Runs whatever is on the worker, including what each job hands over next. */
    void runJobs() {
        while (!jobs.isEmpty()) {
            jobs.poll().run();
        }
    }

    @Test
    void aRunWritesTheDueReadingsOneAtATime() {
        repository.addDue(1);
        repository.addDue(2);
        repository.addDue(3);
        writer.run();
        // only one is ever on the worker at a time, so a summary waits behind at most one set
        assertEquals(1, jobs.size());
        jobs.poll().run();
        assertEquals(List.of(1L), repository.saved);
        assertEquals(1, jobs.size());
        runJobs();
        assertEquals(List.of(1L, 2L, 3L), repository.saved);
        assertEquals("Reading 1", repository.savedTitles.get(0));
        assertFalse(writer.isRunning());
        assertTrue(llm.prompts.get(0).contains("Kind: article"));
        assertTrue(llm.prompts.get(0).contains("From: Wikipedia"));
    }

    @Test
    void aRunDoesNothingWhileTheLastOneIsStillWriting() {
        repository.addDue(1);
        repository.addDue(2);
        writer.run();
        assertTrue(writer.isRunning());
        writer.run();
        assertEquals(1, repository.dueCalls);
        assertEquals(1, jobs.size());
        runJobs();
        assertFalse(writer.isRunning());
        // the next run starts fresh, and has nothing left to do
        writer.run();
        assertEquals(2, repository.dueCalls);
        assertTrue(jobs.isEmpty());
    }

    @Test
    void aRunTakesAtMostPerRun() {
        for (long id = 1; id <= QuickCheckWriter.PER_RUN + 5; id++) {
            repository.addDue(id);
        }
        writer.run();
        runJobs();
        assertEquals(QuickCheckWriter.PER_RUN, repository.saved.size());
        writer.run();
        runJobs();
        assertEquals(QuickCheckWriter.PER_RUN + 5, repository.saved.size());
    }

    @Test
    void theDailyLimitStopsNewSets() {
        repository.writtenToday = QuickCheckWriter.DAILY_LIMIT - 2;
        for (long id = 1; id <= 5; id++) {
            repository.addDue(id);
        }
        writer.run();
        runJobs();
        assertEquals(2, repository.saved.size());
        writer.run();
        assertTrue(jobs.isEmpty());
    }

    @Test
    void withoutAModelNothingIsWritten() {
        repository.addDue(1);
        new QuickCheckWriter(repository, null, jobs::add, clock).run();
        assertTrue(jobs.isEmpty());
        assertEquals(0, repository.dueCalls);
    }

    @Test
    void aBadReplyGetsOneMoreTryThenTheReadingIsLeftAloneForAWhile() {
        repository.addDue(1);
        repository.addDue(2);
        llm.replies.add("not json");
        llm.replies.add("{\"questions\": []}");
        writer.run();
        runJobs();
        // reading 1 failed twice, reading 2 still got written
        assertEquals(List.of(2L), repository.saved);
        writer.run();
        assertTrue(jobs.isEmpty());

        clock.now = clock.now.plus(QuickCheckWriter.RETRY_FAILED_AFTER).plusSeconds(1);
        writer.run();
        runJobs();
        assertEquals(List.of(2L, 1L), repository.saved);
    }

    @Test
    void theSecondTryCanSucceed() {
        repository.addDue(1);
        llm.replies.add("not json");
        writer.run();
        runJobs();
        assertEquals(List.of(1L), repository.saved);
        assertEquals(2, llm.prompts.size());
    }

    @Test
    void failuresCountTowardTheDailyLimit() {
        repository.writtenToday = QuickCheckWriter.DAILY_LIMIT - 1;
        repository.addDue(1);
        repository.addDue(2);
        llm.replies.add("not json");
        llm.replies.add("not json");
        writer.run();
        runJobs();
        // the failure used the last place of the day
        writer.run();
        assertTrue(jobs.isEmpty());
        assertTrue(repository.saved.isEmpty());
    }

    @Test
    void anOllamaErrorEndsTheRun() {
        repository.addDue(1);
        repository.addDue(2);
        llm.replies.add(new IOException("Ollama request failed"));
        writer.run();
        runJobs();
        assertTrue(repository.saved.isEmpty());
        assertFalse(writer.isRunning());
        // the next run tries again
        writer.run();
        runJobs();
        assertEquals(List.of(1L, 2L), repository.saved);
    }

    @Test
    void aDatabaseErrorDoesntStopTheSchedule() {
        repository.failDue = true;
        writer.run();
        assertFalse(writer.isRunning());
        repository.failDue = false;
        repository.addDue(1);
        writer.run();
        runJobs();
        assertEquals(List.of(1L), repository.saved);
    }

    @Test
    void aShutDownWorkerEndsTheRun() {
        repository.addDue(1);
        QuickCheckWriter stopped = new QuickCheckWriter(repository, llm, job -> {
            throw new RejectedExecutionException("shut down");
        }, clock);
        stopped.run();
        assertFalse(stopped.isRunning());
    }

    @Test
    void savedQuestionsAreTheCheckedOnesWithTheAnswerKeptOnItsOption() {
        repository.addDue(1);
        writer.run();
        runJobs();
        List<QuickCheckParser.Question> saved = repository.savedQuestions.get(0);
        assertEquals(3, saved.size());
        assertEquals("Oxygen", saved.get(0).options().get(saved.get(0).answerIndex()));
        assertEquals("Chlorophyll", saved.get(1).options().get(saved.get(1).answerIndex()));
        assertEquals(QuickCheckPrompt.SYSTEM, llm.systems.get(0));
        assertTrue(llm.prompts.get(0).contains("Text: Plants turn light into sugar."));
    }

    @Test
    void itsRunsFallBetweenTheFlashcardRuns() {
        // FlashcardWriter starts 2 minutes in and repeats as often, so the two take turns
        assertEquals(FlashcardWriter.RUN_EVERY, QuickCheckWriter.RUN_EVERY);
        assertTrue(QuickCheckWriter.FIRST_RUN_AFTER.compareTo(FlashcardWriter.FIRST_RUN_AFTER) > 0);
    }

    @Test
    void theScheduleLeavesRoomForSummaries() {
        assertTrue(QuickCheckWriter.FIRST_RUN_AFTER.toMinutes() >= 1);
        assertTrue(QuickCheckWriter.RUN_EVERY.toMinutes() >= 5);
    }
}
