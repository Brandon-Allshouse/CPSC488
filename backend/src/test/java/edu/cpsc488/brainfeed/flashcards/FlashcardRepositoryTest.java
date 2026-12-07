package edu.cpsc488.brainfeed.flashcards;

import edu.cpsc488.brainfeed.db.TestDatabase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// Runs against the real test database (see TestDatabase).
class FlashcardRepositoryTest {

    static final String TEXT = "Some opening text from the article that is long enough to be worth showing on a card.";

    FlashcardRepository sets;
    int space;
    int math;
    int algebra;

    @BeforeEach
    void setUp() {
        sets = new FlashcardRepository(TestDatabase.get());
        TestDatabase.reset();
        space = TestDatabase.topicId("Space");
        math = TestDatabase.topicId("Math");
        algebra = TestDatabase.topicId("Algebra 2");
    }

    static List<FlashcardParser.Card> cards(int count) {
        List<FlashcardParser.Card> cards = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            cards.add(new FlashcardParser.Card("Term " + i, "Meaning " + i + "."));
        }
        return cards;
    }

    /** Adds the topic's Wikipedia reading, titled "Outer space", and returns its id. */
    static long addReading(int topicId) {
        return addReading(topicId, "wikipedia");
    }

    /** Adds the topic's reading from one source (arXiv links by item_key, the wikis by page_id). */
    static long addReading(int topicId, String source) {
        return "arxiv".equals(source)
                ? TestDatabase.number("INSERT INTO topic_readings (topic_id, source, item_key, title, extract) "
                        + "VALUES (?, 'arxiv', '2301.01234', 'Outer space', ?) RETURNING id", topicId, TEXT)
                : TestDatabase.number("INSERT INTO topic_readings (topic_id, source, page_id, title, extract) "
                        + "VALUES (?, ?, 1, 'Outer space', ?) RETURNING id", topicId, source, TEXT);
    }

    /** A reading with a set of `count` cards written for it. Returns the reading id. */
    long readingWithCards(int topicId, String source, int count) {
        long reading = addReading(topicId, source);
        assertTrue(sets.save(reading, "Outer space", cards(count), "m"));
        return reading;
    }

    /** Fills a deck with cards from extra readings' sets, straight in the database (ten cards a set). */
    static void fillDeck(long userId, int count) {
        TestDatabase.exec("""
                INSERT INTO topic_readings (topic_id, source, page_id, title, extract)
                SELECT id, 'wikiversity', id, 'Filler', 'Filler text' FROM topics ORDER BY id LIMIT ?""",
                (count + 9) / 10);
        TestDatabase.exec("""
                INSERT INTO flashcard_sets (reading_id, title, model)
                SELECT id, 'Filler', 'm' FROM topic_readings WHERE title = 'Filler'""");
        TestDatabase.exec("""
                INSERT INTO flashcards (set_id, position, front, back)
                SELECT s.id, p, 'Term ' || p, 'Meaning ' || p FROM flashcard_sets s, generate_series(0, 9) p
                WHERE s.title = 'Filler'""");
        TestDatabase.exec("""
                INSERT INTO user_flashcards (user_id, card_id)
                SELECT ?, f.id FROM flashcards f JOIN flashcard_sets s ON s.id = f.set_id
                WHERE s.title = 'Filler' ORDER BY f.id LIMIT ?""", userId, count);
    }

    @Test
    void aSavedSetComesBackInOrder() {
        long reading = addReading(space);
        assertTrue(sets.find(reading).isEmpty());
        assertTrue(sets.save(reading, "Outer space", cards(6), "gemma4:e4b"));
        FlashcardRepository.SavedSet set = sets.find(reading).orElseThrow();
        assertEquals("Outer space", set.title());
        assertEquals(6, set.cards().size());
        assertEquals("Term 0", set.cards().get(0).front());
        assertEquals("Meaning 5.", set.cards().get(5).back());
        assertEquals(1, sets.writtenInLastDay());
    }

    @Test
    void aReadingOnlyEverHasOneCurrentSet() {
        long reading = addReading(space);
        assertTrue(sets.save(reading, "Outer space", cards(6), "m"));
        assertFalse(sets.save(reading, "Outer space", cards(8), "m"));
        assertEquals(6, sets.find(reading).orElseThrow().cards().size());
        assertEquals(1, TestDatabase.number("SELECT count(*) FROM flashcard_sets"));
    }

    @Test
    void nothingIsSavedForAReadingThatsGoneOrWasRefreshedMeanwhile() {
        assertFalse(sets.save(999_999_999L, "Outer space", cards(6), "m"));
        long reading = addReading(space);
        // the model wrote from "Outer space", but a refresh put another page in the row
        TestDatabase.exec("UPDATE topic_readings SET title = 'Interstellar medium' WHERE id = ?", reading);
        assertFalse(sets.save(reading, "Outer space", cards(6), "m"));
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM flashcards"));
    }

    @Test
    void aStaleSetIsReplacedWithEveryonesSavedCopies() {
        long reading = readingWithCards(space, "wikipedia", 6);
        long user = TestDatabase.addUser("testuser");
        new DeckRepository(TestDatabase.get()).add(user, Set.of(TestDatabase.number("SELECT min(id) FROM flashcards")),
                Instant.now());
        TestDatabase.exec("UPDATE topic_readings SET title = 'Interstellar medium' WHERE id = ?", reading);
        assertTrue(sets.save(reading, "Interstellar medium", cards(4), "m"));
        FlashcardRepository.SavedSet set = sets.find(reading).orElseThrow();
        assertEquals("Interstellar medium", set.title());
        assertEquals(4, set.cards().size());
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM user_flashcards"));
    }

    @Test
    void dueListsShownReadingsWithoutACurrentSetPickedTopicsFirst() {
        long notPicked = addReading(space);
        long picked = addReading(algebra, "wikibooks");
        long done = readingWithCards(math, "wikipedia", 4);
        long hidden = addReading(math, "wikiversity");
        TestDatabase.exec("UPDATE topic_readings SET hidden = true WHERE id = ?", hidden);
        long miss = TestDatabase.number("INSERT INTO topic_readings (topic_id, source) VALUES (?, 'arxiv') RETURNING id", math);
        // someone picked Math, so Algebra 2 (a sub-topic) comes first
        long user = TestDatabase.addUser("testuser");
        TestDatabase.exec("INSERT INTO user_interests (user_id, topic_id) VALUES (?, ?)", user, math);

        List<Long> due = sets.due(10).stream().map(FlashcardRepository.ReadingToWrite::readingId).toList();
        assertEquals(List.of(picked, notPicked), due);
        assertFalse(due.contains(done) || due.contains(hidden) || due.contains(miss));
        FlashcardRepository.ReadingToWrite first = sets.due(1).get(0);
        assertEquals("Algebra 2", first.topic());
        assertEquals("Wikibooks", first.sourceName());
        assertEquals(TEXT, first.text());

        // a refresh that put another page in a reading's row makes its set due again
        TestDatabase.exec("UPDATE topic_readings SET title = 'Numbers' WHERE id = ?", done);
        assertTrue(sets.due(10).stream().anyMatch(r -> r.readingId() == done));
    }

    @Test
    void readingsOfHiddenOrUnreviewedTopicsArentDue() {
        addReading(space);
        TestDatabase.exec("UPDATE topics SET reading_hidden = true WHERE id = ?", space);
        assertTrue(sets.due(10).isEmpty());
    }

    @Test
    void theFeedGetsCardsForItsTopicsAndTheirSubTopics() {
        readingWithCards(algebra, "wikipedia", 4);
        readingWithCards(space, "arxiv", 5);
        List<FlashcardRepository.FeedCard> math = sets.forTopics(List.of(this.math), 1, 40, 0);
        assertEquals(4, math.size());
        FlashcardRepository.FeedCard card = math.get(0);
        assertEquals("Algebra 2", card.topicName());
        assertEquals("wikipedia", card.source());
        assertEquals("Wikipedia", card.sourceName());
        assertEquals("CC BY-SA 4.0", card.license());
        assertTrue(card.url().startsWith("https://en.wikipedia.org/?curid="));
        assertEquals("Outer space", card.title());

        FlashcardRepository.FeedCard paper = sets.forTopics(List.of(space), 1, 40, 0).get(0);
        assertEquals("arXiv", paper.sourceName());
        assertTrue(paper.url().startsWith("https://arxiv.org/abs/"));
        assertEquals(9, sets.forTopics(List.of(this.math, space), 1, 40, 0).size());
        assertTrue(sets.forTopics(List.of(TestDatabase.topicId("History")), 1, 40, 0).isEmpty());
        assertNull(card.image());
    }

    @Test
    void feedCardsCarryTheirReadingsPictureAndAnOpenAlexWorksOwnLicense() {
        long article = readingWithCards(algebra, "wikipedia", 2);
        TestDatabase.exec("""
                UPDATE topic_readings SET image_url = 'https://upload.wikimedia.org/wikipedia/commons/1/11/Chloroplast-new.jpg',
                       image_width = 748, image_height = 501, image_license = 'CC BY-SA 3.0', image_artist = 'Test Artist',
                       image_file = 'Chloroplast-new.jpg'
                WHERE id = ?""", article);
        FlashcardRepository.FeedCard card = sets.forTopics(List.of(math), 1, 40, 0).get(0);
        assertEquals("https://upload.wikimedia.org/wikipedia/commons/1/11/Chloroplast-new.jpg", card.image().url());
        assertEquals(748, card.image().width());
        assertEquals("Test Artist", card.image().artist());
        assertEquals("https://commons.wikimedia.org/wiki/File:Chloroplast-new.jpg", card.image().filePage());
        // an admin hid that file: the card goes without it
        TestDatabase.exec("INSERT INTO blocked_commons_files (file_name, reason) VALUES ('Chloroplast-new.jpg', 'Vandalized')");
        assertNull(sets.forTopics(List.of(math), 1, 40, 0).get(0).image());
        TestDatabase.exec("DELETE FROM blocked_commons_files");

        long work = TestDatabase.number("INSERT INTO topic_readings (topic_id, source, item_key, title, extract, item_license, authors) "
                + "VALUES (?, 'openalex', 'W3005917828', 'Outer space', ?, 'public-domain', 'Ada Lovelace') RETURNING id", space, TEXT);
        // the writer picks OpenAlex readings up like any other
        assertEquals(List.of("OpenAlex"), sets.due(10).stream().map(FlashcardRepository.ReadingToWrite::sourceName).toList());
        assertTrue(sets.save(work, "Outer space", cards(3), "m"));
        FlashcardRepository.FeedCard fromWork = sets.forTopics(List.of(space), 1, 40, 0).get(0);
        assertEquals("OpenAlex", fromWork.sourceName());
        assertEquals("Public domain", fromWork.license());
        assertEquals("https://creativecommons.org/publicdomain/mark/1.0/", fromWork.licenseUrl());
        assertEquals("https://openalex.org/works/W3005917828", fromWork.url());
        assertNull(fromWork.image());
    }

    @Test
    void theSeedFixesTheOrderSoPagesDontRepeat() {
        readingWithCards(space, "wikipedia", 10);
        readingWithCards(space, "wikibooks", 10);
        List<Long> all = ids(sets.forTopics(List.of(space), 7, 40, 0));
        assertEquals(20, all.size());
        assertEquals(20, new HashSet<>(all).size());
        assertEquals(all, ids(sets.forTopics(List.of(space), 7, 40, 0)));
        List<Long> paged = new ArrayList<>(ids(sets.forTopics(List.of(space), 7, 8, 0)));
        paged.addAll(ids(sets.forTopics(List.of(space), 7, 8, 8)));
        paged.addAll(ids(sets.forTopics(List.of(space), 7, 8, 16)));
        assertEquals(all, paged);
        assertFalse(all.equals(ids(sets.forTopics(List.of(space), 8, 40, 0))));
    }

    @Test
    void hiddenStaleAndUnreviewedCardsStayOutOfTheFeed() {
        long reading = readingWithCards(space, "wikipedia", 4);
        TestDatabase.exec("UPDATE topic_readings SET hidden = true WHERE id = ?", reading);
        assertTrue(sets.forTopics(List.of(space), 1, 40, 0).isEmpty());
        TestDatabase.exec("UPDATE topic_readings SET hidden = false WHERE id = ?", reading);
        TestDatabase.exec("UPDATE topics SET reading_hidden = true WHERE id = ?", space);
        assertTrue(sets.forTopics(List.of(space), 1, 40, 0).isEmpty());
        TestDatabase.exec("UPDATE topics SET reading_hidden = false WHERE id = ?", space);
        TestDatabase.exec("UPDATE topic_readings SET title = 'Interstellar medium' WHERE id = ?", reading);
        assertTrue(sets.forTopics(List.of(space), 1, 40, 0).isEmpty());

        // a typed topic waiting for its AI review is only seen by its followers, so its cards aren't public
        long typed = TestDatabase.number("INSERT INTO topics (name, parent_id, source, search_query) VALUES ('Black Holes', ?, 'ai', 'black holes') RETURNING id", space);
        readingWithCards((int) typed, "wikipedia", 4);
        assertTrue(sets.forTopics(List.of(space), 1, 40, 0).isEmpty());
        assertTrue(sets.forTopics(List.of((int) typed), 1, 40, 0).isEmpty());
    }

    @Test
    void deletingAReadingDeletesItsSet() {
        long reading = readingWithCards(space, "wikipedia", 4);
        TestDatabase.exec("DELETE FROM topic_readings WHERE id = ?", reading);
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM flashcard_sets"));
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM flashcards"));
    }

    @Test
    void theDatabaseRefusesBadRows() {
        // no reading, an unknown reading, a card too long and one with a line break
        assertThrows(RuntimeException.class, () -> TestDatabase.exec(
                "INSERT INTO flashcard_sets (title, model) VALUES ('T', 'm')"));
        assertThrows(RuntimeException.class, () -> TestDatabase.exec(
                "INSERT INTO flashcard_sets (reading_id, title, model) VALUES (999999999, 'T', 'm')"));
        readingWithCards(space, "wikipedia", 4);
        long setId = TestDatabase.number("SELECT id FROM flashcard_sets");
        assertThrows(RuntimeException.class, () -> TestDatabase.exec(
                "INSERT INTO flashcards (set_id, position, front, back) VALUES (?, 9, ?, 'b')", setId, "x".repeat(151)));
        assertThrows(RuntimeException.class, () -> TestDatabase.exec(
                "INSERT INTO flashcards (set_id, position, front, back) VALUES (?, 9, 'a', ?)", setId, "line\nbreak"));
    }

    @Test
    void adminsSeeTheNewestSetsWithTheirCardsAndCanRewriteOne() {
        long admin = TestDatabase.addUser("testadmin");
        long reading = readingWithCards(space, "wikibooks", 6);
        long user = TestDatabase.addUser("testuser");
        new DeckRepository(TestDatabase.get()).add(user,
                Set.of(TestDatabase.number("SELECT min(id) FROM flashcards")), Instant.now());

        List<FlashcardRepository.AdminSet> all = sets.adminList("%%", 50);
        assertEquals(1, all.size());
        FlashcardRepository.AdminSet set = all.get(0);
        assertEquals(reading, set.readingId());
        assertEquals("Space", set.topic());
        assertEquals("Wikibooks", set.sourceName());
        assertEquals(6, set.cards().size());
        assertEquals(1, set.savedBy());
        assertEquals(1, sets.adminList("%outer%", 50).size());
        assertEquals(0, sets.adminList("%nothing%", 50).size());

        assertTrue(sets.rewrite(admin, "203.0.113.5", set.id(), "Wrong answers"));
        assertFalse(sets.rewrite(admin, "203.0.113.5", set.id(), "Again"));
        assertTrue(sets.find(reading).isEmpty());
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM user_flashcards"));
        assertEquals("Outer space (#" + set.id() + ")", TestDatabase.text(
                "SELECT target FROM admin_actions WHERE action = 'rewrite_flashcards'"));
        // the writer sees it again
        assertTrue(sets.due(10).stream().anyMatch(r -> r.readingId() == reading));
    }

    @Test
    void theLogTargetFitsItsColumn() {
        String target = FlashcardRepository.target(123, "a".repeat(300));
        assertEquals(FlashcardRepository.MAX_TARGET, target.length());
        assertTrue(target.endsWith("… (#123)"));
    }

    private static List<Long> ids(List<FlashcardRepository.FeedCard> cards) {
        return cards.stream().map(FlashcardRepository.FeedCard::id).toList();
    }
}
