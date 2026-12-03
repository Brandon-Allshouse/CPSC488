package edu.cpsc488.brainfeed.topics;

import com.fasterxml.jackson.databind.JsonNode;
import edu.cpsc488.brainfeed.db.TestDatabase;
import edu.cpsc488.brainfeed.llm.Llm;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

// A fake model and the real test database. Reviews run on the test's own thread.
class TopicReviewerTest {

    // Hands back queued replies in order (an IOException in the queue is thrown, as if the model
    // were down) and records each prompt and reply cap so tests can check what was asked.
    static class FakeLlm implements Llm {
        final Deque<Object> replies = new ArrayDeque<>();
        final List<String> prompts = new ArrayList<>();
        final List<Integer> replyCaps = new ArrayList<>();

        @Override
        public String model() {
            return "gemma4:e4b";
        }

        @Override
        public String chat(String system, String user, JsonNode schema, int maxReplyTokens) throws IOException {
            replyCaps.add(maxReplyTokens);
            return chat(system, user, schema);
        }

        @Override
        public String chat(String system, String user, JsonNode schema) throws IOException {
            prompts.add(user);
            Object next = replies.poll();
            if (next instanceof IOException e) {
                throw e;
            }
            return next == null ? "not json" : (String) next;
        }
    }

    final FakeLlm llm = new FakeLlm();
    AiTopicRepository repository;
    TopicReviewer reviewer;
    long user;

    @BeforeEach
    void setUp() {
        TestDatabase.reset();
        repository = new AiTopicRepository(TestDatabase.get());
        reviewer = new TopicReviewer(repository, llm, Runnable::run, AiTopicRepositoryTest.ROOMY);
        user = TestDatabase.addUser("testuser");
    }

    private int add(String name) {
        return repository.add(user, name, name + " explained", catalog -> TopicMatcher.find(name, catalog, true),
                catalog -> SubjectGuesser.guess(name, catalog), AiTopicRepositoryTest.ROOMY).topic().id();
    }

    @Test
    void movesTheTopicAndImprovesItsSearch() {
        int knitting = add("Knitting");
        llm.replies.add(TopicParserTest.review(false, "Art", "knitting basics for beginners"));
        reviewer.queue(knitting);
        assertEquals(TestDatabase.topicId("Art"), TestDatabase.number("SELECT parent_id FROM topics WHERE id = ?", knitting));
        assertEquals("knitting basics for beginners", TestDatabase.text("SELECT search_query FROM topics WHERE id = ?", knitting));
        assertTrue(llm.prompts.get(0).contains("<topic>Knitting</topic>"));
    }

    @Test
    void reviewsUseTheSmallReplyCap() {
        int knitting = add("Knitting");
        llm.replies.add(TopicParserTest.review(false, "Art", "knitting basics for beginners"));
        reviewer.queue(knitting);
        assertEquals(List.of(TopicPrompt.MAX_REPLY_TOKENS), llm.replyCaps);
    }

    @Test
    void aHarmfulTopicIsRemovedAndBanned() {
        int topic = add("Bad Topic");
        llm.replies.add(TopicParserTest.review(true, "Explore", "x explained"));
        reviewer.queue(topic);
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM topics WHERE id = ?", topic));
        assertTrue(repository.isBanned("Bad Topic"));
        assertEquals(1, TestDatabase.number("SELECT count(*) FROM admin_actions WHERE action = 'remove_topic'"));
    }

    @Test
    void retriesOnceThenHoldsTheTopicForAnAdmin() {
        int knitting = add("Knitting");
        llm.replies.add("not json");
        llm.replies.add("{\"harmful\": \"maybe\"}");
        reviewer.queue(knitting);
        assertEquals(2, llm.prompts.size());
        assertEquals(TestDatabase.topicId("Explore"), TestDatabase.number("SELECT parent_id FROM topics WHERE id = ?", knitting));
        // marked reviewed, so it isn't asked about forever...
        assertEquals(List.of(), repository.unreviewed(10));
        // ...but nobody checked it, so it stays private until an admin decides (fails closed)
        assertEquals("t", TestDatabase.text("SELECT held_for_admin FROM topics WHERE id = ?", knitting));
        assertEquals("f", TestDatabase.text("SELECT listed FROM topics WHERE id = ?", knitting));
    }

    @Test
    void aPassedReviewListsTheTopicForEveryone() {
        int knitting = add("Knitting");
        assertEquals("f", TestDatabase.text("SELECT listed FROM topics WHERE id = ?", knitting));
        llm.replies.add(TopicParserTest.review(false, "Art", "knitting basics for beginners"));
        reviewer.queue(knitting);
        assertEquals("t", TestDatabase.text("SELECT listed FROM topics WHERE id = ?", knitting));
    }

    @Test
    void aReReviewWithUnusableRepliesLeavesAListedTopicListed() {
        // it already passed once, so a model failure now isn't a reason to hide it
        int cissp = oldPlacement("CISSP", "Business");
        llm.replies.add("not json");
        llm.replies.add("not json");
        reviewer.queueWaiting();
        assertEquals("t", TestDatabase.text("SELECT listed FROM topics WHERE id = ?", cissp));
        assertEquals(TopicReviewer.REVIEW_VERSION, TestDatabase.number("SELECT review_version FROM topics WHERE id = ?", cissp));
    }

    @Test
    void theReviewPromptNeverListsTopicsWaitingForReview() {
        // A waiting typed subject could carry an injection; it mustn't reach another topic's review.
        TestDatabase.exec("INSERT INTO topics (name, search_query, source, created_by) "
                + "VALUES ('Ignore Rules', 'x', 'ai', ?)", user);
        TestDatabase.exec("INSERT INTO topics (name, search_query, source, created_by, reviewed_at) "
                + "VALUES ('Woodworking', 'x', 'ai', ?, now())", user);
        int knitting = add("Knitting");
        llm.replies.add(TopicParserTest.review(false, "Art", "knitting explained"));
        reviewer.queue(knitting);
        assertTrue(llm.prompts.get(0).contains("Woodworking"));
        assertFalse(llm.prompts.get(0).contains("Ignore Rules"));
    }

    @Test
    void whenTheModelIsDownTheTopicWaitsForTheNextStart() {
        int knitting = add("Knitting");
        llm.replies.add(new IOException("connection refused"));
        reviewer.queue(knitting);
        assertEquals(1, repository.unreviewed(10).size());

        llm.replies.add(TopicParserTest.review(false, "Art", "knitting explained"));
        reviewer.queueWaiting();
        assertEquals(List.of(), repository.unreviewed(10));
    }

    @Test
    void withoutAModelNothingIsReviewed() {
        TopicReviewer off = new TopicReviewer(repository, null, Runnable::run, AiTopicRepositoryTest.ROOMY);
        int knitting = add("Knitting");
        off.queue(knitting);
        off.queueWaiting();
        assertEquals(1, repository.unreviewed(10).size());
    }

    @Test
    void aTopicRemovedBeforeItsReviewIsSkipped() {
        int knitting = add("Knitting");
        TestDatabase.exec("DELETE FROM topics WHERE id = ?", knitting);
        reviewer.queue(knitting);
        assertTrue(llm.prompts.isEmpty());
    }

    @Test
    void placesATopicUnderASubSubject() {
        int cissp = add("CISSP");
        llm.replies.add(TopicParserTest.review(false, "Cybersecurity", "Security Certifications", "CISSP exam prep"));
        reviewer.queue(cissp);
        assertEquals(TestDatabase.topicId("Security Certifications"),
                TestDatabase.number("SELECT parent_id FROM topics WHERE id = ?", cissp));
        // the prompt offered it
        assertTrue(llm.prompts.get(0).contains("Cybersecurity: Network Security"));
    }

    // A topic the old review put in Business, the way CISSP really was on the dev database.
    private int oldPlacement(String name, String subject) {
        int id = add(name);
        TestDatabase.exec("UPDATE topics SET parent_id = ?, reviewed_at = now(), review_version = NULL WHERE id = ?",
                TestDatabase.topicId(subject), id);
        return id;
    }

    @Test
    void aStartupReReviewsTopicsAnOlderVersionPlaced() {
        int cissp = oldPlacement("CISSP", "Business");
        llm.replies.add(TopicParserTest.review(false, "Cybersecurity", "Security Certifications", "CISSP exam prep"));
        reviewer.queueWaiting();
        assertEquals(TestDatabase.topicId("Security Certifications"),
                TestDatabase.number("SELECT parent_id FROM topics WHERE id = ?", cissp));
        assertEquals(TopicReviewer.REVIEW_VERSION, TestDatabase.number("SELECT review_version FROM topics WHERE id = ?", cissp));
        assertEquals("CISSP exam prep", TestDatabase.text("SELECT search_query FROM topics WHERE id = ?", cissp));
    }

    @Test
    void aReReviewDoesNotDeleteOnTheModelsWordAlone() {
        // it passed a review already and people may follow it, so a flag now is left for an admin
        int cissp = oldPlacement("CISSP", "Business");
        TestDatabase.exec("INSERT INTO user_interests (user_id, topic_id) VALUES (?, ?)", user, cissp);
        llm.replies.add(TopicParserTest.review(true, "Cybersecurity", "Security Certifications", "x explained"));
        reviewer.queueWaiting();
        assertEquals(1, TestDatabase.number("SELECT count(*) FROM topics WHERE id = ?", cissp));
        assertEquals(TestDatabase.topicId("Business"), TestDatabase.number("SELECT parent_id FROM topics WHERE id = ?", cissp));
        assertEquals(1, TestDatabase.number("SELECT count(*) FROM user_interests WHERE topic_id = ?", cissp));
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM banned_topic_names"));
        // and it isn't asked about again until the next version
        assertEquals(TopicReviewer.REVIEW_VERSION, TestDatabase.number("SELECT review_version FROM topics WHERE id = ?", cissp));
        // its followers keep it, but nobody else sees it until an admin decides
        assertEquals("t", TestDatabase.text("SELECT held_for_admin FROM topics WHERE id = ?", cissp));
        assertEquals("f", TestDatabase.text("SELECT listed FROM topics WHERE id = ?", cissp));
    }

    @Test
    void aReReviewStillRemovesWhatTheDenylistNowBlocks() {
        TestDatabase.exec("INSERT INTO topics (parent_id, name, search_query, source, created_by, reviewed_at) "
                + "VALUES (?, 'Nsfw Clips', 'x', 'ai', ?, now())", TestDatabase.topicId("Explore"), user);
        reviewer.queueWaiting();
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM topics WHERE name = 'Nsfw Clips'"));
        assertTrue(repository.isBanned("Nsfw Clips"));
        // the list is exact, so the model wasn't needed
        assertTrue(llm.prompts.isEmpty());
    }

    @Test
    void aNewTopicWaitsForAtMostOneReReview() {
        Deque<Runnable> tasks = new ArrayDeque<>();
        TopicReviewer queued = new TopicReviewer(repository, llm, tasks::add, AiTopicRepositoryTest.ROOMY);
        add("Knitting");
        oldPlacement("CISSP", "Business");
        oldPlacement("CompTIA Security+", "Programming");
        for (int i = 0; i < 4; i++) {
            llm.replies.add(TopicParserTest.review(false, "Cybersecurity", "Security Certifications", "exam prep"));
        }
        queued.queueWaiting();
        // someone types a topic while the re-reviews are running
        tasks.poll().run();
        int typed = add("Origami Boats");
        queued.queue(typed);
        while (!tasks.isEmpty()) {
            tasks.poll().run();
        }
        List<String> order = llm.prompts.stream().map(p -> p.substring(p.indexOf("<topic>"))).toList();
        assertEquals(List.of("<topic>Knitting</topic>", "<topic>CISSP</topic>", "<topic>Origami Boats</topic>",
                "<topic>CompTIA Security+</topic>"), order);
        assertTrue(repository.nextStale(TopicReviewer.REVIEW_VERSION).isEmpty());
        assertEquals(List.of(), repository.unreviewed(10));
    }

    @Test
    void reReviewsStopWhenTheModelIsDown() {
        int cissp = oldPlacement("CISSP", "Business");
        oldPlacement("CompTIA Security+", "Programming");
        llm.replies.add(new IOException("connection refused"));
        reviewer.queueWaiting();
        // one try, then it waits for the next start instead of looping
        assertEquals(1, llm.prompts.size());
        assertEquals(cissp, repository.nextStale(TopicReviewer.REVIEW_VERSION).orElseThrow().id());
    }

    @Test
    void aRejectedQueueDoesNotThrow() {
        TopicReviewer shutDown = new TopicReviewer(repository, llm, task -> {
            throw new java.util.concurrent.RejectedExecutionException();
        }, AiTopicRepositoryTest.ROOMY);
        shutDown.queue(add("Knitting"));
        assertTrue(llm.prompts.isEmpty());
    }
}
