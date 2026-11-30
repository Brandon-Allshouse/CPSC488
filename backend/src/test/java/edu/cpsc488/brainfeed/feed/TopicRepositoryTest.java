package edu.cpsc488.brainfeed.feed;

import edu.cpsc488.brainfeed.db.TestDatabase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// Runs against the real test database (see TestDatabase).
class TopicRepositoryTest {

    TopicRepository topics;
    long user;
    long other;
    int math;
    int algebra;
    int space;

    @BeforeEach
    void setUp() {
        topics = new TopicRepository(TestDatabase.get());
        TestDatabase.reset();
        user = TestDatabase.addUser("testuser");
        other = TestDatabase.addUser("otheruser");
        math = TestDatabase.topicId("Math");
        algebra = TestDatabase.topicId("Algebra 2");
        space = TestDatabase.topicId("Space");
    }

    @Test
    void listsSubjectsAlphabeticallyThenSubSubjects() {
        List<Topic> all = topics.listAll();
        // 23 subjects and 114 sub-subjects, plus the Explore subject (all seeded in R__schema.sql)
        assertEquals(138, all.size());
        List<Topic> subjects = all.stream().filter(topic -> topic.parentId() == null).toList();
        assertEquals(24, subjects.size());
        assertEquals("AI and Data Science", subjects.get(0).name());
        assertEquals("Art", subjects.get(1).name());
        // every subject comes before every sub-subject
        assertNull(all.get(23).parentId());
        assertEquals(math, all.stream().filter(t -> t.name().equals("Algebra 2")).findFirst().orElseThrow().parentId());
        assertTrue(all.stream().noneMatch(Topic::ai));
    }

    @Test
    void marksAiTopics() {
        TestDatabase.exec("INSERT INTO topics (parent_id, name, search_query, source, created_by) VALUES (?, 'Comets', 'comets', 'ai', ?)", space, user);
        assertTrue(topics.listAll().stream().anyMatch(topic -> topic.name().equals("Comets") && topic.ai()));
    }

    @Test
    void interestsAreReplacedAndOnlyEverTheUsersOwn() {
        topics.replaceInterests(user, List.of(math, space));
        topics.replaceInterests(other, List.of(algebra));
        assertEquals(List.of(math, space), topics.findInterests(user));
        topics.replaceInterests(user, List.of(algebra));
        assertEquals(List.of(algebra), topics.findInterests(user));
        assertEquals(List.of(algebra), topics.findInterests(other));
    }

    @Test
    void aFailedReplaceKeepsTheOldInterests() {
        topics.replaceInterests(user, List.of(math));
        // 999999 isn't a topic, so the insert fails and the delete before it must roll back
        assertThrows(RuntimeException.class, () -> topics.replaceInterests(user, List.of(space, 999_999)));
        assertEquals(List.of(math), topics.findInterests(user));
    }

    @Test
    void savingInterestsTwiceAtOnceDoesNotFail() throws Exception {
        // a double click or two open tabs used to be able to hit a duplicate key here
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<?>> results = new ArrayList<>();
            for (int i = 0; i < 20; i++) {
                List<Integer> picks = i % 2 == 0 ? List.of(math, space) : List.of(math, algebra);
                results.add(pool.submit(() -> topics.replaceInterests(user, picks)));
            }
            for (Future<?> result : results) {
                // throws if any of them failed
                result.get();
            }
        } finally {
            pool.shutdown();
        }
        // whichever ran last wins, and nothing is mixed from two requests
        List<Integer> saved = topics.findInterests(user);
        assertTrue(saved.equals(List.of(math, space).stream().sorted().toList())
                || saved.equals(List.of(math, algebra).stream().sorted().toList()), saved.toString());
    }

    @Test
    void pickedTopicsComeFirstForRefresh() {
        topics.replaceInterests(user, List.of(space));
        List<TopicRepository.SearchTopic> due = topics.dueForRefresh(Duration.ofDays(7));
        assertEquals(space, due.get(0).id());
        assertEquals(138, due.size());
    }

    @Test
    void recentlyFetchedTopicsAreNotDue() {
        topics.markFetched(math);
        assertFalse(topics.dueForRefresh(Duration.ofDays(7)).stream().anyMatch(t -> t.id() == math));
        TestDatabase.exec("UPDATE topics SET videos_fetched_at = now() - interval '8 days' WHERE id = ?", math);
        assertTrue(topics.dueForRefresh(Duration.ofDays(7)).stream().anyMatch(t -> t.id() == math));
    }

    @Test
    void theSearchBudgetIsCountedFromTheSearchLog() {
        assertEquals(0, topics.searchesInLastDay());
        topics.recordSearch();
        topics.recordSearch();
        assertEquals(2, topics.searchesInLastDay());
        // marking topics fetched no longer counts on its own; only logged searches do
        topics.markFetched(math);
        assertEquals(2, topics.searchesInLastDay());
    }

    @Test
    void searchesOlderThanADayStopCountingAndOldRowsArePruned() {
        topics.recordSearch();
        TestDatabase.exec("UPDATE youtube_searches SET searched_at = now() - interval '25 hours'");
        assertEquals(0, topics.searchesInLastDay());
        // kept until two days old, then deleted the next time a search is logged
        topics.recordSearch();
        assertEquals(2, TestDatabase.number("SELECT count(*) FROM youtube_searches"));
        TestDatabase.exec("UPDATE youtube_searches SET searched_at = now() - interval '3 days' WHERE searched_at < now() - interval '1 day'");
        topics.recordSearch();
        assertEquals(2, TestDatabase.number("SELECT count(*) FROM youtube_searches"));
        assertEquals(2, topics.searchesInLastDay());
    }

    @Test
    void deletingASearchedTopicDoesntGiveItsSearchBack() {
        // counting from topics.videos_fetched_at lost a search whenever its topic was removed
        long comets = TestDatabase.number("INSERT INTO topics (parent_id, name, search_query, source, created_by) "
                + "VALUES (?, 'Comets', 'comets', 'ai', ?) RETURNING id", space, user);
        topics.recordSearch();
        topics.markFetched((int) comets);
        TestDatabase.exec("DELETE FROM topics WHERE id = ?", comets);
        assertEquals(1, topics.searchesInLastDay());
    }

    @Test
    void theSearchBudgetSurvivesARestart() {
        for (int i = 0; i < FeedRefresher.DAILY_SEARCH_BUDGET; i++) {
            topics.recordSearch();
        }
        // a freshly started backend: new objects, nothing in memory
        FeedRefresherTest.FakeYouTube youtube = new FeedRefresherTest.FakeYouTube();
        FeedRefresher restarted = new FeedRefresher(new TopicRepository(TestDatabase.get()),
                new VideoRepository(TestDatabase.get()), youtube, Runnable::run);
        assertFalse(restarted.fetchMissing(List.of(math)));
        restarted.run();
        assertTrue(youtube.searchedFor.isEmpty());

        // a day later it's back
        TestDatabase.exec("UPDATE youtube_searches SET searched_at = now() - interval '25 hours'");
        assertTrue(restarted.fetchMissing(List.of(math)));
        assertEquals(1, youtube.searchedFor.size());
        assertEquals(1, topics.searchesInLastDay());
    }

    @Test
    void aiTopicsNobodyPickedAreNotRefreshed() {
        long id = TestDatabase.number("INSERT INTO topics (parent_id, name, search_query, source, created_by) "
                + "VALUES (?, 'Comets', 'comets', 'ai', ?) RETURNING id", space, user);
        assertFalse(topics.dueForRefresh(Duration.ofDays(7)).stream().anyMatch(t -> t.id() == id));
        topics.replaceInterests(other, List.of((int) id));
        assertTrue(topics.dueForRefresh(Duration.ofDays(7)).stream().anyMatch(t -> t.id() == id));
    }

    @Test
    void neverFetchedOnlyListsTopicsNeverSearched() {
        topics.markFetched(math);
        List<TopicRepository.SearchTopic> missing = topics.neverFetched(List.of(math, space));
        assertEquals(List.of(space), missing.stream().map(TopicRepository.SearchTopic::id).toList());
        assertEquals("astronomy space explained", missing.get(0).searchQuery());
    }

    @Test
    void existingIdsOnlyReturnsRealTopics() {
        assertEquals(Set.of(math, space), topics.existingIds(List.of(math, space, 99_999)));
        assertEquals(Set.of(), topics.existingIds(List.of(99_999)));
    }
}
