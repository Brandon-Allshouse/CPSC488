package edu.cpsc488.brainfeed.reading;

import edu.cpsc488.brainfeed.db.TestDatabase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// Runs against the real test database (see TestDatabase).
class ReadingRepositoryTest {

    static final Duration FOUND = ReadingRefresher.REFRESH_FOUND;
    static final Duration MISSING = ReadingRefresher.RETRY_MISSING;
    static final String TEXT = "Some opening text from the article that is long enough to be worth showing on a card.";

    ReadingRepository readings;
    int math;
    int algebra;
    int space;
    long user;

    @BeforeEach
    void setUp() {
        readings = new ReadingRepository(TestDatabase.get());
        TestDatabase.reset();
        math = TestDatabase.topicId("Math");
        algebra = TestDatabase.topicId("Algebra 2");
        space = TestDatabase.topicId("Space");
        user = TestDatabase.addUser("testuser");
    }

    static WikipediaClient.Article article(long pageId, String title) {
        return new WikipediaClient.Article(pageId, title, TEXT);
    }

    List<Integer> dueIds(int limit) {
        return readings.due(FOUND, MISSING, limit).stream().map(ReadingRepository.DueTopic::id).toList();
    }

    @Test
    void everyTopicIsDueAtFirstExceptExplore() {
        long topics = TestDatabase.number("SELECT count(*) FROM topics");
        List<ReadingRepository.DueTopic> due = readings.due(FOUND, MISSING, 1000);
        assertEquals(topics - 1, due.size());
        assertTrue(due.stream().noneMatch(topic -> topic.name().equals("Explore")));
    }

    @Test
    void subTopicsComeWithTheirSubjectsName() {
        ReadingRepository.DueTopic algebraTopic = readings.due(FOUND, MISSING, 1000).stream()
                .filter(topic -> topic.id() == algebra).findFirst().orElseThrow();
        assertEquals("Math", algebraTopic.subjectName());
        ReadingRepository.DueTopic mathTopic = readings.due(FOUND, MISSING, 1000).stream()
                .filter(topic -> topic.id() == math).findFirst().orElseThrow();
        assertNull(mathTopic.subjectName());
    }

    @Test
    void seededTopicsCanHaveTheirArticleSetByHand() {
        ReadingRepository.DueTopic spaceTopic = readings.due(FOUND, MISSING, 1000).stream()
                .filter(topic -> topic.id() == space).findFirst().orElseThrow();
        assertEquals("Outer space", spaceTopic.wikipediaTitle());
        // "|" would split the API's titles list, and control characters aren't allowed
        assertThrows(RuntimeException.class, () -> TestDatabase.exec("UPDATE topics SET wikipedia_title = 'A|B' WHERE id = ?", math));
        assertThrows(RuntimeException.class, () -> TestDatabase.exec("UPDATE topics SET wikipedia_title = ? WHERE id = ?", "A" + (char) 10 + "B", math));
    }

    @Test
    void pickedTopicsAreLookedUpFirst() {
        TestDatabase.exec("INSERT INTO user_interests (user_id, topic_id) VALUES (?, ?)", user, space);
        assertEquals(space, dueIds(1).getFirst());
    }

    @Test
    void lookedUpTopicsArentDueUntilTheyreOld() {
        readings.save(math, article(1, "Mathematics"));
        readings.save(space, null);
        List<Integer> due = dueIds(1000);
        assertFalse(due.contains(math));
        assertFalse(due.contains(space));

        // both come back after 30 days: a miss may have an article by then, and a found one may
        // have been vandalized when we copied it
        TestDatabase.exec("UPDATE topic_readings SET fetched_at = now() - interval '29 days'");
        assertFalse(dueIds(1000).contains(math));
        TestDatabase.exec("UPDATE topic_readings SET fetched_at = now() - interval '31 days'");
        due = dueIds(1000);
        assertTrue(due.contains(math));
        assertTrue(due.contains(space));
    }

    @Test
    void neverLookedUpComesBeforeOld() {
        readings.save(math, article(1, "Mathematics"));
        TestDatabase.exec("UPDATE topic_readings SET fetched_at = now() - interval '200 days'");
        List<Integer> due = dueIds(1000);
        assertEquals(math, due.getLast());
    }

    @Test
    void typedTopicsWaitForTheirReview() {
        long comets = TestDatabase.number(
                "INSERT INTO topics (parent_id, name, search_query, source, created_by) VALUES (?, 'Comets', 'comets', 'ai', ?) RETURNING id",
                space, user);
        assertFalse(dueIds(1000).contains((int) comets));
        TestDatabase.exec("UPDATE topics SET reviewed_at = now() WHERE id = ?", comets);
        assertTrue(dueIds(1000).contains((int) comets));
    }

    @Test
    void typedTopicsInExploreAreSearchedWithoutIt() {
        int explore = TestDatabase.topicId("Explore");
        TestDatabase.exec("INSERT INTO topics (parent_id, name, search_query, source, reviewed_at) VALUES (?, 'Cooking', 'cooking', 'ai', now())", explore);
        ReadingRepository.DueTopic cooking = readings.due(FOUND, MISSING, 1000).stream()
                .filter(topic -> topic.name().equals("Cooking")).findFirst().orElseThrow();
        assertNull(cooking.subjectName());
    }

    @Test
    void savingAgainReplacesTheRow() {
        readings.save(math, null);
        readings.save(math, article(5, "Mathematics"));
        assertEquals(1, TestDatabase.number("SELECT count(*) FROM topic_readings WHERE topic_id = ?", math));
        assertEquals("Mathematics", TestDatabase.text("SELECT title FROM topic_readings WHERE topic_id = ?", math));
        readings.save(math, null);
        assertNull(TestDatabase.text("SELECT title FROM topic_readings WHERE topic_id = ?", math));
    }

    @Test
    void aTopicDeletedMeanwhileIsSkipped() {
        readings.save(999_999, article(1, "Gone"));
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM topic_readings"));
    }

    @Test
    void deletingATopicDeletesItsReading() {
        long comets = TestDatabase.number(
                "INSERT INTO topics (parent_id, name, search_query, source, reviewed_at) VALUES (?, 'Comets', 'comets', 'ai', now()) RETURNING id", space);
        readings.save((int) comets, article(3, "Comet"));
        TestDatabase.exec("DELETE FROM topics WHERE id = ?", comets);
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM topic_readings"));
    }

    @Test
    void readingsIncludeSubTopicsAndLeaveOutMisses() {
        readings.save(math, article(1, "Mathematics"));
        readings.save(algebra, article(2, "Algebra"));
        readings.save(TestDatabase.topicId("Calculus"), null);
        readings.save(space, article(3, "Outer space"));
        List<ReadingRepository.Reading> found = readings.forTopics(Set.of(math), 1, 30);
        assertEquals(Set.of("Mathematics", "Algebra"), Set.copyOf(found.stream().map(ReadingRepository.Reading::title).toList()));
        ReadingRepository.Reading algebraReading = found.stream().filter(r -> r.topicId() == algebra).findFirst().orElseThrow();
        assertEquals("Algebra 2", algebraReading.topicName());
        assertEquals("https://en.wikipedia.org/?curid=2", algebraReading.url());
        assertEquals(TEXT, algebraReading.extract());
    }

    @Test
    void theSameArticleShowsOnce() {
        readings.save(math, article(7, "Algebra"));
        readings.save(algebra, article(7, "Algebra"));
        assertEquals(1, readings.forTopics(Set.of(math), 1, 30).size());
    }

    @Test
    void typedTopicsAreHiddenUntilReviewed() {
        long comets = TestDatabase.number(
                "INSERT INTO topics (parent_id, name, search_query, source) VALUES (?, 'Comets', 'comets', 'ai') RETURNING id", space);
        readings.save((int) comets, article(3, "Comet"));
        assertTrue(readings.forTopics(Set.of(space), 1, 30).isEmpty());
        TestDatabase.exec("UPDATE topics SET reviewed_at = now() WHERE id = ?", comets);
        assertEquals(1, readings.forTopics(Set.of(space), 1, 30).size());
    }

    @Test
    void topicsHeldForAnAdminAreHiddenAndNotLookedUp() {
        long comets = TestDatabase.number("INSERT INTO topics (parent_id, name, search_query, source, reviewed_at, "
                + "held_for_admin) VALUES (?, 'Comets', 'comets', 'ai', now(), true) RETURNING id", space);
        // never looked up while it's held...
        assertTrue(readings.due(FOUND, MISSING, 1000).stream().noneMatch(t -> t.id() == comets));
        // ...and a reading it already had isn't shown
        readings.save((int) comets, article(3, "Comet"));
        assertTrue(readings.forTopics(Set.of(space), 1, 30).isEmpty());
        TestDatabase.exec("UPDATE topics SET held_for_admin = false WHERE id = ?", comets);
        assertEquals(1, readings.forTopics(Set.of(space), 1, 30).size());
    }

    @Test
    void theSeedShufflesTheOrderButKeepsItStable() {
        List<Integer> subs = IntStream.range(0, 10).mapToObj(i -> (int) TestDatabase.number(
                "SELECT id FROM topics WHERE parent_id = ? ORDER BY id OFFSET ? LIMIT 1", math, i)).toList();
        for (int i = 0; i < subs.size(); i++) {
            readings.save(subs.get(i), article(100 + i, "Article " + i));
        }
        List<Integer> first = readings.forTopics(Set.of(math), 1, 30).stream().map(ReadingRepository.Reading::topicId).toList();
        assertEquals(first, readings.forTopics(Set.of(math), 1, 30).stream().map(ReadingRepository.Reading::topicId).toList());
        boolean anyDifferent = IntStream.range(2, 8).anyMatch(seed -> !first.equals(
                readings.forTopics(Set.of(math), seed, 30).stream().map(ReadingRepository.Reading::topicId).toList()));
        assertTrue(anyDifferent);
        assertEquals(3, readings.forTopics(Set.of(math), 1, 3).size());
    }

    @Test
    void unknownTopicsJustMatchNothing() {
        assertTrue(readings.forTopics(Set.of(-1, 999_999), 0, 30).isEmpty());
    }

    @Test
    void theDatabaseRefusesHalfRowsAndHiddenCharacters() {
        assertThrows(RuntimeException.class, () -> TestDatabase.exec(
                "INSERT INTO topic_readings (topic_id, page_id) VALUES (?, 1)", math));
        assertThrows(RuntimeException.class, () -> TestDatabase.exec(
                "INSERT INTO topic_readings (topic_id, page_id, title, extract) VALUES (?, 1, 'Math', ?)", math, "tab\there"));
        assertThrows(RuntimeException.class, () -> TestDatabase.exec(
                "INSERT INTO topic_readings (topic_id, page_id, title, extract) VALUES (?, 1, ?, 'text')", math, "two\nlines"));
        assertThrows(RuntimeException.class, () -> TestDatabase.exec(
                "INSERT INTO topic_readings (topic_id, page_id, title, extract) VALUES (?, 1, 'Math', ?)", math, "x".repeat(701)));
        // paragraph breaks are fine
        TestDatabase.exec("INSERT INTO topic_readings (topic_id, page_id, title, extract) VALUES (?, 1, 'Math', ?)", math, "one\n\ntwo");
    }

    @Test
    void anAdminsRefreshRequestComesFirstAndSavingClearsIt() {
        readings.save(math, article(1, "Mathematics"));
        // fresh, so not due
        assertFalse(dueIds(1000).contains(math));
        TestDatabase.exec("UPDATE topic_readings SET refresh_requested = true WHERE topic_id = ?", math);
        // ahead even of topics never looked up
        assertEquals(List.of(math), dueIds(1));

        readings.save(math, article(1, "Mathematics"));
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM topic_readings WHERE refresh_requested"));
        assertFalse(dueIds(1000).contains(math));
    }

    @Test
    void aHiddenReadingIsLeftOutAndStaysHiddenAfterARefresh() {
        readings.save(math, article(1, "Mathematics"));
        readings.save(algebra, article(2, "Algebra"));
        TestDatabase.exec("UPDATE topics SET reading_hidden = true WHERE id = ?", math);
        assertEquals(List.of(algebra), readings.forTopics(Set.of(math), 1, 30).stream()
                .map(ReadingRepository.Reading::topicId).toList());

        // the refresher still updates it (so an admin can check the new copy), but it stays hidden
        TestDatabase.exec("UPDATE topic_readings SET refresh_requested = true WHERE topic_id = ?", math);
        assertTrue(dueIds(1000).contains(math));
        readings.save(math, article(1, "Mathematics"));
        assertEquals(List.of(algebra), readings.forTopics(Set.of(math), 1, 30).stream()
                .map(ReadingRepository.Reading::topicId).toList());

        TestDatabase.exec("UPDATE topics SET reading_hidden = false WHERE id = ?", math);
        assertEquals(2, readings.forTopics(Set.of(math), 1, 30).size());
    }
}
