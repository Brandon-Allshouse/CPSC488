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

    static final Instant NOW = Instant.parse("2026-12-04T12:00:00Z");

    DeckRepository decks;
    long user;
    long otherUser;
    List<Long> cards;
    long reading;

    @BeforeEach
    void setUp() {
        decks = new DeckRepository(TestDatabase.get());
        TestDatabase.reset();
        reading = FlashcardRepositoryTest.addReading(TestDatabase.topicId("Space"), "wikibooks");
        new FlashcardRepository(TestDatabase.get()).save(reading, "Outer space", FlashcardRepositoryTest.cards(6), "m");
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
        assertEquals("wikibooks", first.source());
        assertEquals("Wikibooks", first.sourceName());
        assertEquals("Outer space", first.title());
        assertEquals("Space", first.topicName());
        assertEquals(reading, first.readingId());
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

    private long reviewsOn(long userId, String day) {
        return TestDatabase.number("SELECT coalesce(sum(reviews), 0) FROM flashcard_review_days WHERE user_id = ? AND day = CAST(? AS date)",
                userId, day);
    }

    @Test
    void reviewsCountTowardTheDailyGoalButEarlyOnesDont() {
        decks.add(user, cards, NOW);
        decks.review(user, cards.get(0), true, NOW);
        decks.review(user, cards.get(1), false, NOW);
        // not due again until tomorrow, so this one changes nothing and isn't counted
        assertEquals(DeckRepository.ReviewStatus.NOT_DUE, decks.review(user, cards.get(0), true, NOW).orElseThrow().status());
        assertEquals(2, reviewsOn(user, "2026-12-04"));
        assertEquals(0, reviewsOn(otherUser, "2026-12-04"));
    }

    @Test
    void reviewsAreCountedByUtcDayAndOldDaysAreDropped() {
        decks.add(user, cards, NOW);
        decks.review(user, cards.get(0), true, Instant.parse("2026-12-04T23:59:59Z"));
        decks.review(user, cards.get(1), true, Instant.parse("2026-12-05T00:00:00Z"));
        assertEquals(0, reviewsOn(user, "2026-12-04"));
        assertEquals(1, reviewsOn(user, "2026-12-05"));
        assertEquals(1, TestDatabase.number("SELECT count(*) FROM flashcard_review_days WHERE user_id = ?", user));
    }

    @Test
    void parallelReviewsOfDifferentCardsAllCountAndOneCardCountsOnce() throws Exception {
        decks.add(user, cards, NOW);
        ExecutorService pool = Executors.newFixedThreadPool(12);
        try {
            List<Future<?>> reviews = new ArrayList<>();
            for (long card : cards) {
                // each card twice at once: only one of the two finds it due
                reviews.add(pool.submit(() -> decks.review(user, card, true, NOW)));
                reviews.add(pool.submit(() -> decks.review(user, card, true, NOW)));
            }
            for (Future<?> review : reviews) {
                review.get();
            }
        } finally {
            pool.shutdown();
        }
        assertEquals(cards.size(), reviewsOn(user, "2026-12-04"));
    }

    @Test
    void deletingTheAccountDeletesItsReviewCounts() {
        decks.add(user, cards, NOW);
        decks.review(user, cards.get(0), true, NOW);
        TestDatabase.exec("DELETE FROM users WHERE id = ?", user);
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM flashcard_review_days"));
    }

    private static void fillDeck(long userId, int count) {
        FlashcardRepositoryTest.fillDeck(userId, count);
    }
}
