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

    static ReadingSource.Found article(long pageId, String title) {
        return ReadingSource.Found.page(pageId, title, TEXT);
    }

    List<Integer> dueIds(int limit) {
        return readings.due(Source.WIKIPEDIA, FOUND, MISSING, limit).stream().map(ReadingRepository.DueTopic::id).toList();
    }

    @Test
    void everyTopicIsDueAtFirstExceptExplore() {
        long topics = TestDatabase.number("SELECT count(*) FROM topics");
        List<ReadingRepository.DueTopic> due = readings.due(Source.WIKIPEDIA, FOUND, MISSING, 1000);
        assertEquals(topics - 1, due.size());
        assertTrue(due.stream().noneMatch(topic -> topic.name().equals("Explore")));
    }

    @Test
    void subTopicsComeWithTheirSubjectsName() {
        ReadingRepository.DueTopic algebraTopic = readings.due(Source.WIKIPEDIA, FOUND, MISSING, 1000).stream()
                .filter(topic -> topic.id() == algebra).findFirst().orElseThrow();
        assertEquals("Math", algebraTopic.subjectName());
        ReadingRepository.DueTopic mathTopic = readings.due(Source.WIKIPEDIA, FOUND, MISSING, 1000).stream()
                .filter(topic -> topic.id() == math).findFirst().orElseThrow();
        assertNull(mathTopic.subjectName());
    }

    @Test
    void seededTopicsCanHaveTheirArticleSetByHand() {
        ReadingRepository.DueTopic spaceTopic = readings.due(Source.WIKIPEDIA, FOUND, MISSING, 1000).stream()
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
        readings.save(math, Source.WIKIPEDIA, article(1, "Mathematics"));
        readings.save(space, Source.WIKIPEDIA, null);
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
        readings.save(math, Source.WIKIPEDIA, article(1, "Mathematics"));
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
        ReadingRepository.DueTopic cooking = readings.due(Source.WIKIPEDIA, FOUND, MISSING, 1000).stream()
                .filter(topic -> topic.name().equals("Cooking")).findFirst().orElseThrow();
        assertNull(cooking.subjectName());
    }

    @Test
    void savingAgainReplacesTheRow() {
        readings.save(math, Source.WIKIPEDIA, null);
        readings.save(math, Source.WIKIPEDIA, article(5, "Mathematics"));
        assertEquals(1, TestDatabase.number("SELECT count(*) FROM topic_readings WHERE topic_id = ?", math));
        assertEquals("Mathematics", TestDatabase.text("SELECT title FROM topic_readings WHERE topic_id = ?", math));
        readings.save(math, Source.WIKIPEDIA, null);
        assertNull(TestDatabase.text("SELECT title FROM topic_readings WHERE topic_id = ?", math));
    }

    @Test
    void aTopicDeletedMeanwhileIsSkipped() {
        readings.save(999_999, Source.WIKIPEDIA, article(1, "Gone"));
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM topic_readings"));
    }

    @Test
    void deletingATopicDeletesItsReading() {
        long comets = TestDatabase.number(
                "INSERT INTO topics (parent_id, name, search_query, source, reviewed_at) VALUES (?, 'Comets', 'comets', 'ai', now()) RETURNING id", space);
        readings.save((int) comets, Source.WIKIPEDIA, article(3, "Comet"));
        TestDatabase.exec("DELETE FROM topics WHERE id = ?", comets);
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM topic_readings"));
    }

    @Test
    void readingsIncludeSubTopicsAndLeaveOutMisses() {
        readings.save(math, Source.WIKIPEDIA, article(1, "Mathematics"));
        readings.save(algebra, Source.WIKIPEDIA, article(2, "Algebra"));
        readings.save(TestDatabase.topicId("Calculus"), Source.WIKIPEDIA, null);
        readings.save(space, Source.WIKIPEDIA, article(3, "Outer space"));
        List<ReadingRepository.Reading> found = readings.forTopics(Set.of(math), 1, 30);
        assertEquals(Set.of("Mathematics", "Algebra"), Set.copyOf(found.stream().map(ReadingRepository.Reading::title).toList()));
        ReadingRepository.Reading algebraReading = found.stream().filter(r -> r.topicId() == algebra).findFirst().orElseThrow();
        assertEquals("Algebra 2", algebraReading.topicName());
        assertEquals("https://en.wikipedia.org/?curid=2", algebraReading.url());
        assertEquals(TEXT, algebraReading.extract());
    }

    @Test
    void theSameArticleShowsOnce() {
        readings.save(math, Source.WIKIPEDIA, article(7, "Algebra"));
        readings.save(algebra, Source.WIKIPEDIA, article(7, "Algebra"));
        assertEquals(1, readings.forTopics(Set.of(math), 1, 30).size());
    }

    @Test
    void typedTopicsAreHiddenUntilReviewed() {
        long comets = TestDatabase.number(
                "INSERT INTO topics (parent_id, name, search_query, source) VALUES (?, 'Comets', 'comets', 'ai') RETURNING id", space);
        readings.save((int) comets, Source.WIKIPEDIA, article(3, "Comet"));
        assertTrue(readings.forTopics(Set.of(space), 1, 30).isEmpty());
        TestDatabase.exec("UPDATE topics SET reviewed_at = now() WHERE id = ?", comets);
        assertEquals(1, readings.forTopics(Set.of(space), 1, 30).size());
    }

    @Test
    void topicsHeldForAnAdminAreHiddenAndNotLookedUp() {
        long comets = TestDatabase.number("INSERT INTO topics (parent_id, name, search_query, source, reviewed_at, "
                + "held_for_admin) VALUES (?, 'Comets', 'comets', 'ai', now(), true) RETURNING id", space);
        // never looked up while it's held...
        assertTrue(readings.due(Source.WIKIPEDIA, FOUND, MISSING, 1000).stream().noneMatch(t -> t.id() == comets));
        // ...and a reading it already had isn't shown
        readings.save((int) comets, Source.WIKIPEDIA, article(3, "Comet"));
        assertTrue(readings.forTopics(Set.of(space), 1, 30).isEmpty());
        TestDatabase.exec("UPDATE topics SET held_for_admin = false WHERE id = ?", comets);
        assertEquals(1, readings.forTopics(Set.of(space), 1, 30).size());
    }

    @Test
    void theSeedShufflesTheOrderButKeepsItStable() {
        List<Integer> subs = IntStream.range(0, 10).mapToObj(i -> (int) TestDatabase.number(
                "SELECT id FROM topics WHERE parent_id = ? ORDER BY id OFFSET ? LIMIT 1", math, i)).toList();
        for (int i = 0; i < subs.size(); i++) {
            readings.save(subs.get(i), Source.WIKIPEDIA, article(100 + i, "Article " + i));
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
        readings.save(math, Source.WIKIPEDIA, article(1, "Mathematics"));
        // fresh, so not due
        assertFalse(dueIds(1000).contains(math));
        TestDatabase.exec("UPDATE topic_readings SET refresh_requested = true WHERE topic_id = ?", math);
        // ahead even of topics never looked up
        assertEquals(List.of(math), dueIds(1));

        readings.save(math, Source.WIKIPEDIA, article(1, "Mathematics"));
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM topic_readings WHERE refresh_requested"));
        assertFalse(dueIds(1000).contains(math));
    }

    @Test
    void aHiddenReadingIsLeftOutAndStaysHiddenAfterARefresh() {
        readings.save(math, Source.WIKIPEDIA, article(1, "Mathematics"));
        readings.save(algebra, Source.WIKIPEDIA, article(2, "Algebra"));
        TestDatabase.exec("UPDATE topics SET reading_hidden = true WHERE id = ?", math);
        assertEquals(List.of(algebra), readings.forTopics(Set.of(math), 1, 30).stream()
                .map(ReadingRepository.Reading::topicId).toList());

        // the refresher still updates it (so an admin can check the new copy), but it stays hidden
        TestDatabase.exec("UPDATE topic_readings SET refresh_requested = true WHERE topic_id = ?", math);
        assertTrue(dueIds(1000).contains(math));
        readings.save(math, Source.WIKIPEDIA, article(1, "Mathematics"));
        assertEquals(List.of(algebra), readings.forTopics(Set.of(math), 1, 30).stream()
                .map(ReadingRepository.Reading::topicId).toList());

        TestDatabase.exec("UPDATE topics SET reading_hidden = false WHERE id = ?", math);
        assertEquals(2, readings.forTopics(Set.of(math), 1, 30).size());
    }

    @Test
    void eachSourceHasItsOwnRowAndItsOwnTurn() {
        readings.save(math, Source.WIKIPEDIA, article(1, "Mathematics"));
        // a source's lookup doesn't make the topic look done for the others
        assertFalse(dueIds(1000).contains(math));
        assertTrue(readings.due(Source.WIKIBOOKS, FOUND, MISSING, 1000).stream().anyMatch(t -> t.id() == math));
        readings.save(math, Source.WIKIBOOKS, article(1, "Calculus: Introduction"));
        readings.save(math, Source.ARXIV, ReadingSource.Found.paper("1312.3824", "An introduction to spinors", TEXT));
        assertEquals(3, TestDatabase.number("SELECT count(*) FROM topic_readings WHERE topic_id = ?", math));
        assertFalse(readings.due(Source.ARXIV, FOUND, MISSING, 1000).stream().anyMatch(t -> t.id() == math));
    }

    @Test
    void readingsSayWhereTheyreFromWithTheirLicenseAndLink() {
        readings.save(math, Source.WIKIBOOKS, article(575, "Calculus"));
        readings.save(algebra, Source.ARXIV, ReadingSource.Found.paper("1312.3824", "An introduction to spinors", TEXT));
        List<ReadingRepository.Reading> found = readings.forTopics(Set.of(math), 1, 30);
        ReadingRepository.Reading book = found.stream().filter(r -> r.source().equals("wikibooks")).findFirst().orElseThrow();
        assertEquals("Wikibooks", book.sourceName());
        assertEquals("https://en.wikibooks.org/?curid=575", book.url());
        assertEquals("CC BY-SA 4.0", book.license());
        assertEquals("https://creativecommons.org/licenses/by-sa/4.0/", book.licenseUrl());
        ReadingRepository.Reading paper = found.stream().filter(r -> r.source().equals("arxiv")).findFirst().orElseThrow();
        assertEquals("https://arxiv.org/abs/1312.3824", paper.url());
        assertEquals("CC0 1.0", paper.license());
        assertTrue(paper.id() > 0);
        assertTrue(book.id() != paper.id());
    }

    @Test
    void theFeedTakesTurnsBetweenSources() {
        List<Integer> subs = IntStream.range(0, 6).mapToObj(i -> (int) TestDatabase.number(
                "SELECT id FROM topics WHERE parent_id = ? ORDER BY id OFFSET ? LIMIT 1", math, i)).toList();
        for (int i = 0; i < subs.size(); i++) {
            readings.save(subs.get(i), Source.WIKIPEDIA, article(100 + i, "Article " + i));
        }
        readings.save(subs.get(0), Source.WIKIBOOKS, article(5, "Book"));
        readings.save(subs.get(1), Source.ARXIV, ReadingSource.Found.paper("2301.01234", "Lecture notes", TEXT));
        for (long seed = 0; seed < 5; seed++) {
            List<String> order = readings.forTopics(Set.of(math), seed, 30).stream().map(ReadingRepository.Reading::source).toList();
            assertEquals(8, order.size());
            // the first three are one from each source, not three from Wikipedia
            assertEquals(Set.of("wikipedia", "wikibooks", "arxiv"), Set.copyOf(order.subList(0, 3)));
        }
    }

    @Test
    void oneSourcesReadingCanBeHiddenOnItsOwn() {
        readings.save(math, Source.WIKIPEDIA, article(1, "Mathematics"));
        readings.save(math, Source.WIKIBOOKS, article(2, "Mathematics book"));
        TestDatabase.exec("UPDATE topic_readings SET hidden = true WHERE topic_id = ? AND source = 'wikibooks'", math);
        assertEquals(List.of("wikipedia"), readings.forTopics(Set.of(math), 1, 30).stream().map(ReadingRepository.Reading::source).toList());
        // a refresh updates the row in place: same id, still hidden
        long id = TestDatabase.number("SELECT id FROM topic_readings WHERE topic_id = ? AND source = 'wikibooks'", math);
        readings.save(math, Source.WIKIBOOKS, article(3, "Mathematics book"));
        assertEquals(id, TestDatabase.number("SELECT id FROM topic_readings WHERE topic_id = ? AND source = 'wikibooks'", math));
        assertEquals(1, readings.forTopics(Set.of(math), 1, 30).size());
    }

    @Test
    void byIdOnlyFindsReadingsTheFeedWouldShow() {
        readings.save(math, Source.WIKIPEDIA, article(1, "Mathematics"));
        long id = TestDatabase.number("SELECT id FROM topic_readings WHERE topic_id = ?", math);
        assertEquals("Mathematics", readings.byId(id).orElseThrow().title());
        assertTrue(readings.byId(id + 1000).isEmpty());
        TestDatabase.exec("UPDATE topic_readings SET hidden = true WHERE id = ?", id);
        assertTrue(readings.byId(id).isEmpty());
        TestDatabase.exec("UPDATE topic_readings SET hidden = false WHERE id = ?", id);
        TestDatabase.exec("UPDATE topics SET reading_hidden = true WHERE id = ?", math);
        assertTrue(readings.byId(id).isEmpty());
        // a miss has no text to show
        readings.save(space, Source.WIKIPEDIA, null);
        assertTrue(readings.byId(TestDatabase.number("SELECT id FROM topic_readings WHERE topic_id = ?", space)).isEmpty());
    }

    @Test
    void theDatabaseKeepsEachSourcesIdsApart() {
        // a wiki reading needs a page id, an arXiv one a paper id, never the other way round
        assertThrows(RuntimeException.class, () -> TestDatabase.exec(
                "INSERT INTO topic_readings (topic_id, source, item_key, title, extract) VALUES (?, 'wikibooks', '1234.5678', 'A', 'B')", math));
        assertThrows(RuntimeException.class, () -> TestDatabase.exec(
                "INSERT INTO topic_readings (topic_id, source, page_id, title, extract) VALUES (?, 'arxiv', 5, 'A', 'B')", math));
        // only the allow-listed sources, and no odd characters in a paper id (it goes in a link)
        assertThrows(RuntimeException.class, () -> TestDatabase.exec(
                "INSERT INTO topic_readings (topic_id, source) VALUES (?, 'example')", math));
        assertThrows(RuntimeException.class, () -> TestDatabase.exec(
                "INSERT INTO topic_readings (topic_id, source, item_key, title, extract) VALUES (?, 'arxiv', 'a b?c=1', 'A', 'B')", math));
        TestDatabase.exec("INSERT INTO topic_readings (topic_id, source, item_key, title, extract) VALUES (?, 'arxiv', 'hep-th/9812234', 'A', 'B')", math);
        // one row per topic and source
        assertThrows(RuntimeException.class, () -> TestDatabase.exec(
                "INSERT INTO topic_readings (topic_id, source) VALUES (?, 'arxiv')", math));
    }

    @Test
    void rowsFromAnOlderPickerAreDueAtOnce() {
        readings.save(math, Source.WIKIBOOKS, article(1, "C programming: Further math"));
        assertFalse(readings.due(Source.WIKIBOOKS, FOUND, MISSING, 1000).stream().anyMatch(t -> t.id() == math));
        // a row the first picker saved (picker_version 1, or NULL from before the column)
        TestDatabase.exec("UPDATE topic_readings SET picker_version = NULL WHERE topic_id = ?", math);
        List<Integer> due = readings.due(Source.WIKIBOOKS, FOUND, MISSING, 1000).stream().map(ReadingRepository.DueTopic::id).toList();
        assertTrue(due.contains(math));
        // and ahead of rows that are only old
        TestDatabase.exec("UPDATE topic_readings SET picker_version = 1 WHERE topic_id = ?", math);
        // it may be showing a wrong page, so it comes before topics never looked up
        assertEquals(math, readings.due(Source.WIKIBOOKS, FOUND, MISSING, 1).getFirst().id());
        readings.save(space, Source.WIKIBOOKS, null);
        TestDatabase.exec("UPDATE topic_readings SET fetched_at = now() - interval '40 days' WHERE topic_id = ?", space);
        due = readings.due(Source.WIKIBOOKS, FOUND, MISSING, 1000).stream().map(ReadingRepository.DueTopic::id).toList();
        assertTrue(due.indexOf(math) < due.indexOf(space));
        // saving with the new picker marks it, so it isn't asked again
        readings.save(math, Source.WIKIBOOKS, null);
        assertEquals(LearningWikiClient.PICKER_VERSION, TestDatabase.number(
                "SELECT picker_version FROM topic_readings WHERE topic_id = ? AND source = 'wikibooks'", math));
        assertFalse(readings.due(Source.WIKIBOOKS, FOUND, MISSING, 1000).stream().anyMatch(t -> t.id() == math));
        // arXiv's picker didn't change, so its old rows wait their 30 days
        readings.save(algebra, Source.ARXIV, ReadingSource.Found.paper("1312.3824", "An introduction to spinors", TEXT));
        TestDatabase.exec("UPDATE topic_readings SET picker_version = NULL WHERE source = 'arxiv'");
        assertFalse(readings.due(Source.ARXIV, FOUND, MISSING, 1000).stream().anyMatch(t -> t.id() == algebra));
        // Wikipedia's went to 2 for pictures, so articles saved without one are looked up again
        readings.save(math, Source.WIKIPEDIA, article(1, "Mathematics"));
        TestDatabase.exec("UPDATE topic_readings SET picker_version = NULL WHERE source = 'wikipedia'");
        assertTrue(dueIds(1000).contains(math));
    }

    static WikiImage picture() {
        return WikiImage.of(WikiImageTest.URL, 640, 640, "CC BY-SA 4.0", "At09kg, Wattcle, Nefronus", "Photosynthesis en.svg");
    }

    @Test
    void aWikiReadingKeepsItsPictureAndCreditUntilARefreshDropsIt() {
        readings.save(math, Source.WIKIPEDIA, article(1, "Mathematics").withImage(picture()));
        ReadingRepository.Reading reading = readings.forTopics(Set.of(math), 1, 30).getFirst();
        assertEquals(picture(), reading.image());
        assertEquals("https://commons.wikimedia.org/wiki/File:Photosynthesis_en.svg", reading.image().filePage());
        assertNull(reading.authors());
        assertNull(reading.year());
        assertEquals(picture(), readings.byId(reading.id()).orElseThrow().image());
        // the article lost its picture: the refresh takes it away too
        readings.save(math, Source.WIKIPEDIA, article(1, "Mathematics"));
        assertNull(readings.byId(reading.id()).orElseThrow().image());
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM topic_readings WHERE image_url IS NOT NULL"));
        // a miss keeps nothing
        readings.save(math, Source.WIKIPEDIA, article(1, "Mathematics").withImage(picture()));
        readings.save(math, Source.WIKIPEDIA, null);
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM topic_readings WHERE image_file IS NOT NULL"));
    }

    @Test
    void aPictureAnAdminHidIsNeverSavedOrShownAgain() {
        readings.save(math, Source.WIKIPEDIA, article(1, "Mathematics").withImage(picture()));
        long id = readings.forTopics(Set.of(math), 1, 30).getFirst().id();
        TestDatabase.exec("INSERT INTO blocked_commons_files (file_name, reason) VALUES ('Photosynthesis en.svg', 'Vandalized')");
        // a picture stored before the block isn't shown, in the feed or by id
        assertNull(readings.forTopics(Set.of(math), 1, 30).getFirst().image());
        assertNull(readings.byId(id).orElseThrow().image());

        // the next refresh finds the same file again: the read is saved, the picture isn't
        readings.save(math, Source.WIKIPEDIA, article(1, "Mathematics").withImage(picture()));
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM topic_readings WHERE image_file IS NOT NULL"));
        assertEquals("Mathematics", readings.byId(id).orElseThrow().title());
        // another topic whose page has the same picture doesn't get it either
        readings.save(algebra, Source.WIKIBOOKS, article(2, "Algebra").withImage(picture()));
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM topic_readings WHERE image_file IS NOT NULL"));

        // allowed again: the next refresh brings it back
        TestDatabase.exec("DELETE FROM blocked_commons_files");
        readings.save(math, Source.WIKIPEDIA, article(1, "Mathematics").withImage(picture()));
        assertEquals(picture(), readings.byId(id).orElseThrow().image());
    }

    @Test
    void theDatabaseRefusesABadBlockedFileName() {
        String insert = "INSERT INTO blocked_commons_files (file_name, reason) VALUES (?, ?)";
        for (String bad : new String[]{"", "a/b.jpg", "File:b.jpg", "a_b.jpg", "a\nb.jpg", "a[1].jpg", "x".repeat(241)}) {
            assertThrows(RuntimeException.class, () -> TestDatabase.exec(insert, bad, "Vandalized"), bad);
        }
        assertThrows(RuntimeException.class, () -> TestDatabase.exec(insert, "A.jpg", ""));
        assertThrows(RuntimeException.class, () -> TestDatabase.exec(insert, "A.jpg", "x".repeat(201)));
        TestDatabase.exec(insert, "A.jpg", "Vandalized");
        // one row per file
        assertThrows(RuntimeException.class, () -> TestDatabase.exec(insert, "A.jpg", "Again"));
    }

    @Test
    void anOpenAlexWorkHasItsOwnLicenseAuthorsAndYear() {
        readings.save(algebra, Source.OPENALEX, ReadingSource.Found.work("W3005917828", "A wish list for photosynthesis research",
                TEXT, "Xin-Guang Zhu, Donald R. Ort and others", 2020, "cc-by-sa"));
        ReadingRepository.Reading work = readings.forTopics(Set.of(math), 1, 30).getFirst();
        assertEquals("openalex", work.source());
        assertEquals("OpenAlex", work.sourceName());
        assertEquals("https://openalex.org/works/W3005917828", work.url());
        assertEquals("CC BY-SA", work.license());
        assertEquals("https://creativecommons.org/licenses/by-sa/4.0/", work.licenseUrl());
        assertEquals("Xin-Guang Zhu, Donald R. Ort and others", work.authors());
        assertEquals(2020, work.year());
        assertNull(work.image());
        // a year is optional
        readings.save(algebra, Source.OPENALEX, ReadingSource.Found.work("W1", "Algebra notes", TEXT, "Ada Lovelace", null, "cc0"));
        ReadingRepository.Reading noYear = readings.byId(work.id()).orElseThrow();
        assertNull(noYear.year());
        assertEquals("CC0 1.0", noYear.license());
    }

    @Test
    void theDatabaseRefusesPicturesAndWorksThatBreakTheRules() {
        long row = TestDatabase.number("INSERT INTO topic_readings (topic_id, source, page_id, title, extract) "
                + "VALUES (?, 'wikipedia', 1, 'Mathematics', ?) RETURNING id", math, TEXT);
        String set = "UPDATE topic_readings SET image_url = ?, image_width = 640, image_height = 480, "
                + "image_license = 'CC0', image_file = 'A.jpg' WHERE id = ?";
        TestDatabase.exec(set, "https://upload.wikimedia.org/wikipedia/commons/a/ab/A.jpg", row);
        for (String url : new String[]{
                "https://evil.example.com/wikipedia/commons/a/ab/A.jpg",
                "http://upload.wikimedia.org/wikipedia/commons/a/ab/A.jpg",
                "https://upload.wikimedia.org/wikipedia/commons/a/ab/A.jpg?x=1",
                "https://upload.wikimedia.org/wikipedia/commons/a/ab/../../A.jpg",
                "javascript:alert(1)",
        }) {
            assertThrows(RuntimeException.class, () -> TestDatabase.exec(set, url, row), url);
        }
        // half a picture, a file name that could change the link, a picture on an arXiv row
        assertThrows(RuntimeException.class, () -> TestDatabase.exec("UPDATE topic_readings SET image_license = NULL WHERE id = ?", row));
        assertThrows(RuntimeException.class, () -> TestDatabase.exec("UPDATE topic_readings SET image_file = 'a/b.jpg' WHERE id = ?", row));
        assertThrows(RuntimeException.class, () -> TestDatabase.exec("UPDATE topic_readings SET image_file = 'File:b.jpg' WHERE id = ?", row));
        assertThrows(RuntimeException.class, () -> TestDatabase.exec("UPDATE topic_readings SET image_width = 0 WHERE id = ?", row));
        assertThrows(RuntimeException.class, () -> TestDatabase.exec(
                "INSERT INTO topic_readings (topic_id, source, item_key, title, extract, image_url, image_width, image_height, "
                        + "image_license, image_file) VALUES (?, 'arxiv', '1312.3824', 'Spinors', ?, "
                        + "'https://upload.wikimedia.org/wikipedia/commons/a/ab/A.jpg', 1, 1, 'CC0', 'A.jpg')", algebra, TEXT));
        // an OpenAlex work needs its license and authors; other sources can't have them
        assertThrows(RuntimeException.class, () -> TestDatabase.exec(
                "INSERT INTO topic_readings (topic_id, source, item_key, title, extract, authors) "
                        + "VALUES (?, 'openalex', 'W1', 'Work', ?, 'Ada')", algebra, TEXT));
        assertThrows(RuntimeException.class, () -> TestDatabase.exec(
                "INSERT INTO topic_readings (topic_id, source, item_key, title, extract, authors, item_license) "
                        + "VALUES (?, 'openalex', 'W1', 'Work', ?, 'Ada', 'cc-by-nc')", algebra, TEXT));
        assertThrows(RuntimeException.class, () -> TestDatabase.exec(
                "UPDATE topic_readings SET item_license = 'cc-by', authors = 'Ada' WHERE id = ?", row));
        TestDatabase.exec("INSERT INTO topic_readings (topic_id, source, item_key, title, extract, authors, item_license) "
                + "VALUES (?, 'openalex', 'W1', 'Work', ?, 'Ada', 'cc-by')", algebra, TEXT);
    }

    @Test
    void dueTopicsCarryTheWikipediaTitlesFoundForThemAndTheirSubject() {
        readings.save(math, Source.WIKIPEDIA, article(1, "Mathematics"));
        ReadingRepository.DueTopic mathTopic = readings.due(Source.WIKIBOOKS, FOUND, MISSING, 1000).stream()
                .filter(t -> t.id() == math).findFirst().orElseThrow();
        assertEquals("Mathematics", mathTopic.foundTitle());
        assertNull(mathTopic.subjectTitle());
        ReadingRepository.DueTopic algebraTopic = readings.due(Source.WIKIBOOKS, FOUND, MISSING, 1000).stream()
                .filter(t -> t.id() == algebra).findFirst().orElseThrow();
        assertNull(algebraTopic.foundTitle());
        assertEquals("Mathematics", algebraTopic.subjectTitle());
        // a subject's title set by hand wins
        ReadingRepository.DueTopic comets = readings.due(Source.WIKIBOOKS, FOUND, MISSING, 1000).stream()
                .filter(t -> "Solar System".equals(t.name())).findFirst().orElseThrow();
        assertEquals("Outer space", comets.subjectTitle());
    }
}
