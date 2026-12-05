package edu.cpsc488.brainfeed.flashcards;

import edu.cpsc488.brainfeed.db.TestDatabase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// Runs against the real test database (see TestDatabase).
class DeckRepositoryTest {

    static final String VIDEO = "video000001";
    static final Instant NOW = Instant.parse("2026-12-04T12:00:00Z");

    DeckRepository decks;
    long user;
    long otherUser;
    List<Long> cards;

    @BeforeEach
    void setUp() {
        decks = new DeckRepository(TestDatabase.get());
        TestDatabase.reset();
        TestDatabase.addVideo(VIDEO, TestDatabase.topicId("Space"));
        new FlashcardRepository(TestDatabase.get()).save(FlashcardSource.video(VIDEO), "transcript", "Video one",
                FlashcardRepositoryTest.cards(6), "m");
        cards = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            cards.add(TestDatabase.number("SELECT id FROM flashcards ORDER BY position OFFSET ? LIMIT 1", i));
        }
        user = TestDatabase.addUser("testuser");
        otherUser = TestDatabase.addUser("otheruser");
    }

    @Test
    void addedCardsStartInBoxOneAndAreDueRightAway() {
        DeckRepository.Added added = decks.add(user, cards, NOW);
        assertEquals(6, added.added());
        assertEquals(6, added.total());
        List<DeckRepository.DeckCard> deck = decks.list(user);
        assertEquals(6, deck.size());
        DeckRepository.DeckCard first = deck.get(0);
        assertEquals(1, first.box());
        assertEquals(NOW, first.dueAt());
        assertEquals("transcript", first.source());
        assertEquals("Video one", first.title());
        assertEquals(VIDEO, first.youtubeId());
        assertEquals(null, first.readingId());
    }

    @Test
    void addingTheSameCardAgainChangesNothing() {
        decks.add(user, List.of(cards.get(0)), NOW);
        decks.review(user, cards.get(0), true, NOW);
        DeckRepository.Added again = decks.add(user, cards.subList(0, 2), NOW.plusSeconds(60));
        assertEquals(1, again.added());
        assertEquals(2, again.total());
        // still in box 2, not reset
        assertEquals(2, decks.list(user).stream().filter(c -> c.id() == cards.get(0)).findFirst().orElseThrow().box());
    }

    @Test
    void idsThatArentCardsAreSkipped() {
        DeckRepository.Added added = decks.add(user, List.of(cards.get(0), 999_999_999L), NOW);
        assertEquals(1, added.added());
        assertEquals(0, decks.add(user, List.of(999_999_999L), NOW).added());
    }

    @Test
    void decksArePrivate() {
        decks.add(user, cards, NOW);
        assertTrue(decks.list(otherUser).isEmpty());
        assertTrue(decks.review(otherUser, cards.get(0), true, NOW).isEmpty());
        assertFalse(decks.remove(otherUser, cards.get(0)));
        assertEquals(Set.of(), decks.savedAmong(otherUser, cards));
        assertEquals(6, decks.list(user).size());
    }

    @Test
    void reviewsFollowTheLeitnerBoxes() {
        decks.add(user, List.of(cards.get(0)), NOW);
        DeckRepository.Reviewed gotIt = decks.review(user, cards.get(0), true, NOW).orElseThrow();
        assertEquals(DeckRepository.ReviewStatus.REVIEWED, gotIt.status());
        assertEquals(2, gotIt.box());
        assertEquals(NOW.plus(Duration.ofDays(2)), gotIt.dueAt());

        // too early: nothing changes
        DeckRepository.Reviewed early = decks.review(user, cards.get(0), true, NOW.plus(Duration.ofDays(1))).orElseThrow();
        assertEquals(DeckRepository.ReviewStatus.NOT_DUE, early.status());
        assertEquals(2, early.box());

        Instant later = NOW.plus(Duration.ofDays(2));
        DeckRepository.Reviewed missed = decks.review(user, cards.get(0), false, later).orElseThrow();
        assertEquals(1, missed.box());
        assertEquals(later.plus(Duration.ofDays(1)), missed.dueAt());
        assertEquals(1, TestDatabase.number("SELECT count(*) FROM user_flashcards WHERE reviewed_at IS NOT NULL"));
    }

    @Test
    void theListShowsTheSoonestDueFirst() {
        decks.add(user, cards.subList(0, 3), NOW);
        decks.review(user, cards.get(0), true, NOW);
        List<Long> order = decks.list(user).stream().map(DeckRepository.DeckCard::id).toList();
        assertEquals(cards.get(0), order.get(2));
    }

    @Test
    void removingACardOnlyTakesItOutOfThatDeck() {
        decks.add(user, cards, NOW);
        decks.add(otherUser, cards, NOW);
        assertTrue(decks.remove(user, cards.get(0)));
        assertFalse(decks.remove(user, cards.get(0)));
        assertEquals(5, decks.list(user).size());
        assertEquals(6, decks.list(otherUser).size());
        assertEquals(1, TestDatabase.number("SELECT count(*) FROM flashcards WHERE id = ?", cards.get(0)));
    }

    @Test
    void savedAmongMarksTheCardsInTheDeck() {
        decks.add(user, cards.subList(0, 2), NOW);
        assertEquals(Set.of(cards.get(0), cards.get(1)), decks.savedAmong(user, cards));
        assertEquals(Set.of(), decks.savedAmong(user, List.of()));
    }

    @Test
    void aFullDeckRefusesNewCardsAndAddsNothing() {
        fillDeck(user, DeckRepository.MAX_CARDS - 1);
        assertThrows(DeckRepository.DeckFullException.class, () -> decks.add(user, cards.subList(0, 2), NOW));
        assertEquals(DeckRepository.MAX_CARDS - 1, TestDatabase.number("SELECT count(*) FROM user_flashcards WHERE user_id = ?", user));
        assertEquals(1, decks.add(user, List.of(cards.get(0)), NOW).added());
        // cards already in the deck don't count against the limit
        assertEquals(0, decks.add(user, List.of(cards.get(0)), NOW).added());
    }

    @Test
    void parallelAddsCantGoPastTheLimit() throws Exception {
        fillDeck(user, DeckRepository.MAX_CARDS - 3);
        ExecutorService pool = Executors.newFixedThreadPool(6);
        try {
            List<Future<?>> adds = new ArrayList<>();
            for (long card : cards) {
                adds.add(pool.submit(() -> {
                    try {
                        decks.add(user, List.of(card), NOW);
                    } catch (DeckRepository.DeckFullException expected) {
                        // some of them are meant to be refused
                    }
                }));
            }
            for (Future<?> add : adds) {
                add.get();
            }
        } finally {
            pool.shutdown();
        }
        assertEquals(DeckRepository.MAX_CARDS, TestDatabase.number("SELECT count(*) FROM user_flashcards WHERE user_id = ?", user));
    }

    @Test
    void deletingTheAccountDeletesTheDeck() {
        decks.add(user, cards, NOW);
        TestDatabase.exec("DELETE FROM users WHERE id = ?", user);
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM user_flashcards"));
        assertEquals(6, TestDatabase.number("SELECT count(*) FROM flashcards"));
    }

    // Fills a deck with cards from extra sets, straight in the database (ten cards a set).
    private static void fillDeck(long userId, int count) {
        int sets = (count + 9) / 10;
        TestDatabase.exec("""
                INSERT INTO videos (youtube_id, topic_id, title, channel_title, published_at)
                SELECT 'filler' || lpad(g::text, 5, '0'), ?, 'Filler', 'Test Channel', now()
                FROM generate_series(1, ?) g""", TestDatabase.topicId("Space"), sets);
        TestDatabase.exec("""
                INSERT INTO flashcard_sets (youtube_id, source, title, model)
                SELECT youtube_id, 'transcript', 'Filler', 'm' FROM videos WHERE title = 'Filler'""");
        TestDatabase.exec("""
                INSERT INTO flashcards (set_id, position, front, back)
                SELECT s.id, p, 'Term ' || p, 'Meaning ' || p FROM flashcard_sets s, generate_series(0, 9) p
                WHERE s.title = 'Filler'""");
        TestDatabase.exec("""
                INSERT INTO user_flashcards (user_id, card_id)
                SELECT ?, f.id FROM flashcards f JOIN flashcard_sets s ON s.id = f.set_id
                WHERE s.title = 'Filler' ORDER BY f.id LIMIT ?""", userId, count);
    }
}
