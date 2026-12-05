package edu.cpsc488.brainfeed.flashcards;

import edu.cpsc488.brainfeed.db.TestDatabase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// Runs against the real test database (see TestDatabase).
class FlashcardRepositoryTest {

    static final String VIDEO = "video000001";
    static final String TEXT = "Some opening text from the article that is long enough to be worth showing on a card.";

    FlashcardRepository sets;
    int space;

    @BeforeEach
    void setUp() {
        sets = new FlashcardRepository(TestDatabase.get());
        TestDatabase.reset();
        space = TestDatabase.topicId("Space");
        TestDatabase.addVideo(VIDEO, space);
    }

    static List<FlashcardParser.Card> cards(int count) {
        List<FlashcardParser.Card> cards = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            cards.add(new FlashcardParser.Card("Term " + i, "Meaning " + i + "."));
        }
        return cards;
    }

    /** Adds the topic's Wikipedia reading and returns its id. */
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

    @Test
    void aSavedSetComesBackInOrder() {
        assertTrue(sets.find(FlashcardSource.video(VIDEO)).isEmpty());
        assertTrue(sets.save(FlashcardSource.video(VIDEO), "transcript", "Video " + VIDEO, cards(6), "gemma4:e4b"));
        FlashcardRepository.SavedSet set = sets.find(FlashcardSource.video(VIDEO)).orElseThrow();
        assertEquals("transcript", set.source());
        assertEquals("Video " + VIDEO, set.title());
        assertEquals(6, set.cards().size());
        assertEquals("Term 0", set.cards().get(0).front());
        assertEquals("Meaning 5.", set.cards().get(5).back());
        assertEquals(1, sets.writtenInLastDay());
    }

    @Test
    void aSourceOnlyEverHasOneSet() {
        assertTrue(sets.save(FlashcardSource.video(VIDEO), "description", "T", cards(6), "m"));
        assertFalse(sets.save(FlashcardSource.video(VIDEO), "description", "T", cards(8), "m"));
        assertEquals(6, sets.find(FlashcardSource.video(VIDEO)).orElseThrow().cards().size());
        assertEquals(1, TestDatabase.number("SELECT count(*) FROM flashcard_sets"));
    }

    @Test
    void aVideoThatWasBannedMeanwhileIsntSaved() {
        assertFalse(sets.save(FlashcardSource.video("video000002"), "description", "T", cards(6), "m"));
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM flashcards"));
    }

    @Test
    void readingsAndVideosAreKeptApart() {
        long wikipedia = addReading(space);
        long wikibooks = addReading(space, "wikibooks");
        assertTrue(sets.save(FlashcardSource.reading(wikipedia), "reading", "Outer space", cards(4), "m"));
        assertTrue(sets.save(FlashcardSource.reading(wikibooks), "reading", "Outer space", cards(5), "m"));
        assertTrue(sets.save(FlashcardSource.video(VIDEO), "transcript", "T", cards(6), "m"));
        // one topic's readings from two sources each get their own set
        assertEquals(4, sets.find(FlashcardSource.reading(wikipedia)).orElseThrow().cards().size());
        assertEquals(5, sets.find(FlashcardSource.reading(wikibooks)).orElseThrow().cards().size());
        assertEquals(6, sets.find(FlashcardSource.video(VIDEO)).orElseThrow().cards().size());
        assertFalse(sets.save(FlashcardSource.reading(999_999_999L), "reading", "T", cards(4), "m"));
    }

    @Test
    void deletingAReadingOrItsTopicDeletesItsSet() {
        long reading = addReading(space);
        sets.save(FlashcardSource.reading(reading), "reading", "Outer space", cards(4), "m");
        TestDatabase.exec("DELETE FROM topic_readings WHERE id = ?", reading);
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM flashcard_sets"));
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM flashcards"));
    }

    @Test
    void aSetCanBeDeletedOnItsOwn() {
        long reading = addReading(space);
        sets.save(FlashcardSource.reading(reading), "reading", "Outer space", cards(4), "m");
        long setId = TestDatabase.number("SELECT id FROM flashcard_sets");
        assertTrue(sets.delete(setId));
        assertFalse(sets.delete(setId));
        assertTrue(sets.find(FlashcardSource.reading(reading)).isEmpty());
    }

    @Test
    void videoInfoSaysWhatTheSummaryWasWrittenFrom() {
        FlashcardRepository.VideoInfo info = sets.videoInfo(VIDEO).orElseThrow();
        assertEquals("Video " + VIDEO, info.title());
        assertEquals("Space", info.topic());
        assertNull(info.studySource());
        TestDatabase.exec("INSERT INTO video_study (youtube_id, summary, questions, model, source) "
                + "VALUES (?, 'S', '[{}, {}, {}]', 'm', 'description')", VIDEO);
        assertEquals("description", sets.videoInfo(VIDEO).orElseThrow().studySource());
        assertTrue(sets.videoInfo("video000002").isEmpty());
    }

    @Test
    void onlyReadingsPeopleCanSeeAreFound() {
        assertTrue(sets.reading(1L).isEmpty());
        long id = addReading(space, "arxiv");
        FlashcardRepository.ReadingInfo reading = sets.reading(id).orElseThrow();
        assertEquals("Outer space", reading.title());
        assertEquals("Space", reading.topic());
        assertEquals(TEXT, reading.text());
        assertEquals("arXiv", reading.sourceName());

        // hidden by an admin: the whole topic, or just this reading
        TestDatabase.exec("UPDATE topics SET reading_hidden = true WHERE id = ?", space);
        assertTrue(sets.reading(id).isEmpty());
        TestDatabase.exec("UPDATE topics SET reading_hidden = false WHERE id = ?", space);
        TestDatabase.exec("UPDATE topic_readings SET hidden = true WHERE id = ?", id);
        assertTrue(sets.reading(id).isEmpty());
        TestDatabase.exec("UPDATE topic_readings SET hidden = false WHERE id = ?", id);
        // a miss (nothing found) has nothing to read
        TestDatabase.exec("UPDATE topic_readings SET item_key = NULL, title = NULL, extract = NULL WHERE id = ?", id);
        assertTrue(sets.reading(id).isEmpty());
    }

    @Test
    void banningTheVideoDeletesItsSetAndEveryonesSavedCards() {
        sets.save(FlashcardSource.video(VIDEO), "transcript", "T", cards(6), "m");
        long user = TestDatabase.addUser("testuser");
        long card = TestDatabase.number("SELECT min(id) FROM flashcards");
        new DeckRepository(TestDatabase.get()).add(user, Set.of(card), Instant.now());
        TestDatabase.exec("DELETE FROM videos WHERE youtube_id = ?", VIDEO);
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM flashcard_sets"));
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM flashcards"));
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM user_flashcards"));
    }

    @Test
    void theDatabaseRefusesBadRows() {
        // neither source, both sources, and a card too long
        assertThrows(RuntimeException.class, () -> TestDatabase.exec(
                "INSERT INTO flashcard_sets (source, title, model) VALUES ('reading', 'T', 'm')"));
        assertThrows(RuntimeException.class, () -> TestDatabase.exec(
                "INSERT INTO flashcard_sets (youtube_id, reading_id, source, title, model) VALUES (?, ?, 'reading', 'T', 'm')",
                VIDEO, addReading(space)));
        assertThrows(RuntimeException.class, () -> TestDatabase.exec(
                "INSERT INTO flashcard_sets (youtube_id, source, title, model) VALUES (?, 'reading', 'T', 'm')", VIDEO));
        sets.save(FlashcardSource.video(VIDEO), "transcript", "T", cards(4), "m");
        long setId = TestDatabase.number("SELECT id FROM flashcard_sets");
        assertThrows(RuntimeException.class, () -> TestDatabase.exec(
                "INSERT INTO flashcards (set_id, position, front, back) VALUES (?, 9, ?, 'b')", setId, "x".repeat(151)));
        assertThrows(RuntimeException.class, () -> TestDatabase.exec(
                "INSERT INTO flashcards (set_id, position, front, back) VALUES (?, 9, 'a', ?)", setId, "line\nbreak"));
    }

    @Test
    void adminsSeeTheNewestSetsWithTheirCardsAndCanRewriteOne() {
        long admin = TestDatabase.addUser("testadmin");
        sets.save(FlashcardSource.video(VIDEO), "transcript", "Video one", cards(6), "m");
        long reading = addReading(space);
        sets.save(FlashcardSource.reading(reading), "reading", "Outer space", cards(4), "m");
        long user = TestDatabase.addUser("testuser");
        new DeckRepository(TestDatabase.get()).add(user,
                Set.of(TestDatabase.number("SELECT min(id) FROM flashcards")), Instant.now());

        List<FlashcardRepository.AdminSet> all = sets.adminList("%%", 50);
        assertEquals(2, all.size());
        FlashcardRepository.AdminSet video = all.stream().filter(set -> VIDEO.equals(set.youtubeId())).findFirst().orElseThrow();
        assertEquals(6, video.cards().size());
        assertEquals(1, video.savedBy());
        assertEquals(reading, all.stream().filter(set -> set.youtubeId() == null).findFirst().orElseThrow().readingId());
        assertEquals(1, sets.adminList("%outer%", 50).size());

        assertTrue(sets.rewrite(admin, "203.0.113.5", video.id(), "Wrong answers"));
        assertFalse(sets.rewrite(admin, "203.0.113.5", video.id(), "Again"));
        assertTrue(sets.find(FlashcardSource.video(VIDEO)).isEmpty());
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM user_flashcards"));
        assertEquals("Video one (#" + video.id() + ")", TestDatabase.text(
                "SELECT target FROM admin_actions WHERE action = 'rewrite_flashcards'"));
    }

    @Test
    void theLogTargetFitsItsColumn() {
        String target = FlashcardRepository.target(123, "a".repeat(300));
        assertEquals(FlashcardRepository.MAX_TARGET, target.length());
        assertTrue(target.endsWith("… (#123)"));
    }
}
