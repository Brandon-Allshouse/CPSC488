package edu.cpsc488.brainfeed.flashcards;

import com.fasterxml.jackson.databind.JsonNode;
import edu.cpsc488.brainfeed.ApiException;
import edu.cpsc488.brainfeed.RequestBodies;
import edu.cpsc488.brainfeed.RequestLimit;
import edu.cpsc488.brainfeed.auth.AuthController;
import edu.cpsc488.brainfeed.auth.User;
import edu.cpsc488.brainfeed.feed.FeedController;
import edu.cpsc488.brainfeed.feed.NumberInput;
import io.javalin.config.RoutesConfig;
import io.javalin.http.Context;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/**
 * "My flashcards", each signed-in user's own deck ("Flashcards API" in docs/api.md):
 * <ul>
 *   <li>GET /api/me/flashcards: the deck, due cards first, with counts</li>
 *   <li>POST /api/me/flashcards: adds shared cards by id (one card or a whole set)</li>
 *   <li>POST /api/me/flashcards/{cardId}/review: "Got it" or "Still learning"</li>
 *   <li>DELETE /api/me/flashcards/{cardId}: takes a card out</li>
 * </ul>
 * All need a login. The user always comes from the session and the time from the server; the
 * Leitner schedule ({@link Leitner}) is worked out here, never taken from the request.
 */
public class DeckController {

    // A whole set is at most this many cards (FlashcardParser.MAX_CARDS), so one add never needs more.
    static final int MAX_CARDS_PER_ADD = FlashcardParser.MAX_CARDS;
    static final String GOT_IT = "got_it";
    static final String STILL_LEARNING = "still_learning";
    static final String NOT_IN_DECK = "That card isn't in your flashcards.";
    static final String NOT_DUE = "That card isn't due yet.";
    static final String DECK_FULL = "Your flashcards are full (" + DeckRepository.MAX_CARDS
            + " cards). Remove some before adding more.";
    static final String NO_SUCH_CARDS = "Those flashcards aren't available any more.";

    /** POST /api/me/flashcards: {"cardIds": [1, 2]}. JsonNode, so "1", 1.5 and null are refused. */
    record AddRequest(JsonNode cardIds) {
    }

    /** POST .../review: {"result": "got_it" | "still_learning"}. */
    record ReviewRequest(JsonNode result) {
    }

    private final DeckRepository decks;
    private final Function<Context, Optional<User>> currentUser;
    private final Clock clock;
    // Same numbers as the feed's reads and writes (see FeedController). A review is a write; 120 a
    // minute per account is one every half second, well past anyone flipping cards.
    private final RequestLimit readLimit = RequestLimit.perIp("flashcard_deck_reads_rate_limited",
            FeedController.READS_PER_IP_PER_MINUTE, FeedController.SLOW_DOWN);
    private final RequestLimit writeLimit = RequestLimit.perIpAndUser("flashcard_deck_writes_rate_limited",
            FeedController.WRITES_PER_IP_PER_MINUTE, FeedController.WRITES_PER_USER_PER_MINUTE,
            FeedController.SLOW_DOWN_CHANGES);

    /** Wired up in App; the user comes from the session cookie. */
    public DeckController(DeckRepository decks, AuthController auth) {
        this(decks, auth::currentUser, Clock.systemUTC());
    }

    /** Lets tests stand in for the session lookup and the clock. */
    DeckController(DeckRepository decks, Function<Context, Optional<User>> currentUser, Clock clock) {
        this.decks = decks;
        this.currentUser = currentUser;
        this.clock = clock;
    }

    /** Adds the deck routes. */
    public void register(RoutesConfig routes) {
        routes.get("/api/me/flashcards", this::handleList);
        routes.post("/api/me/flashcards", this::handleAdd);
        routes.post("/api/me/flashcards/{cardId}/review", this::handleReview);
        routes.delete("/api/me/flashcards/{cardId}", this::handleRemove);
    }

    /** The logged-in user, or a 401. */
    private User requireUser(Context ctx) {
        return currentUser.apply(ctx).orElseThrow(ApiException::notLoggedIn);
    }

    /** Checks the write limit per IP, then the session, then per account. */
    private User requireWriter(Context ctx) {
        String ipKey = writeLimit.checkIp(ctx);
        User user = requireUser(ctx);
        writeLimit.checkUser(ctx, ipKey, user.id());
        return user;
    }

    /** GET /api/me/flashcards: the deck with total, due and per-box counts. */
    private void handleList(Context ctx) {
        readLimit.checkIp(ctx);
        User user = requireUser(ctx);
        ctx.json(deck(decks.list(user.id()), clock.instant()));
    }

    /**
     * The list response. due is worked out with the server's clock, so the page never has to
     * trust the browser's. nextDueAt is the soonest card that isn't due yet, for "next review".
     */
    static Map<String, Object> deck(List<DeckRepository.DeckCard> cards, Instant now) {
        int[] boxes = new int[Leitner.LAST_BOX];
        int due = 0;
        Instant nextDueAt = null;
        List<Map<String, Object>> list = new ArrayList<>();
        for (DeckRepository.DeckCard card : cards) {
            boolean isDue = Leitner.isDue(card.dueAt(), now);
            boxes[card.box() - 1]++;
            if (isDue) {
                due++;
            } else if (nextDueAt == null || card.dueAt().isBefore(nextDueAt)) {
                nextDueAt = card.dueAt();
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", card.id());
            item.put("front", card.front());
            item.put("back", card.back());
            item.put("box", card.box());
            item.put("dueAt", card.dueAt());
            item.put("due", isDue);
            item.put("title", card.title());
            item.put("topicName", card.topicName());
            item.put("source", card.source());
            item.put("sourceName", card.sourceName());
            item.put("readingId", card.readingId());
            list.add(item);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("total", cards.size());
        body.put("due", due);
        body.put("max", DeckRepository.MAX_CARDS);
        body.put("boxes", boxes);
        body.put("nextDueAt", nextDueAt);
        body.put("cards", list);
        return body;
    }

    /** POST /api/me/flashcards: adds 1 to {@link #MAX_CARDS_PER_ADD} shared cards to the deck. */
    private void handleAdd(Context ctx) {
        User user = requireWriter(ctx);
        Set<Long> ids = cardIds(RequestBodies.parse(ctx, AddRequest.class).cardIds());
        DeckRepository.Added added;
        try {
            added = decks.add(user.id(), ids, clock.instant());
        } catch (DeckRepository.DeckFullException e) {
            throw ApiException.conflict(DECK_FULL);
        }
        // Nothing added and nothing already there: none of the ids are cards (a set an admin
        // rewrote while the page was open, say).
        if (added.added() == 0 && decks.savedAmong(user.id(), ids).isEmpty()) {
            throw ApiException.notFound(NO_SUCH_CARDS);
        }
        ctx.json(Map.of("added", added.added(), "total", added.total()));
    }

    /** POST /api/me/flashcards/{cardId}/review: moves a due card through the boxes. */
    private void handleReview(Context ctx) {
        User user = requireWriter(ctx);
        long cardId = parseCardId(ctx.pathParam("cardId"));
        boolean gotIt = result(RequestBodies.parse(ctx, ReviewRequest.class).result());
        DeckRepository.Reviewed reviewed = decks.review(user.id(), cardId, gotIt, clock.instant())
                .orElseThrow(() -> ApiException.notFound(NOT_IN_DECK));
        if (reviewed.status() == DeckRepository.ReviewStatus.NOT_DUE) {
            throw ApiException.conflict(NOT_DUE);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("box", reviewed.box());
        body.put("dueAt", reviewed.dueAt());
        ctx.json(body);
    }

    /** DELETE /api/me/flashcards/{cardId}: 204, or 404 if it wasn't in the deck. */
    private void handleRemove(Context ctx) {
        User user = requireWriter(ctx);
        long cardId = parseCardId(ctx.pathParam("cardId"));
        if (!decks.remove(user.id(), cardId)) {
            throw ApiException.notFound(NOT_IN_DECK);
        }
        ctx.status(204);
    }

    /** The "cardIds" list: 1 to MAX_CARDS_PER_ADD positive whole numbers, repeats dropped, or a 400. */
    static Set<Long> cardIds(JsonNode node) {
        if (node == null || !node.isArray() || node.isEmpty()) {
            throw ApiException.badRequest("Send the card ids as a list, like [1, 2].");
        }
        if (node.size() > MAX_CARDS_PER_ADD) {
            throw ApiException.badRequest("Add at most " + MAX_CARDS_PER_ADD + " cards at a time.");
        }
        Set<Long> ids = new LinkedHashSet<>();
        for (JsonNode id : node) {
            if (!id.isIntegralNumber() || !id.canConvertToLong() || id.longValue() < 1) {
                throw ApiException.badRequest("Card ids must be positive whole numbers.");
            }
            ids.add(id.longValue());
        }
        return ids;
    }

    /** true for "got_it", false for "still_learning", otherwise a 400. */
    static boolean result(JsonNode node) {
        if (node != null && node.isTextual()) {
            if (GOT_IT.equals(node.textValue())) {
                return true;
            }
            if (STILL_LEARNING.equals(node.textValue())) {
                return false;
            }
        }
        throw ApiException.badRequest("Result must be \"got_it\" or \"still_learning\".");
    }

    /** A card id from the URL: plain digits, at least 1, or a 400. */
    static long parseCardId(String text) {
        Long id = NumberInput.parse(text);
        if (id == null || id < 1 || !text.equals(text.strip())) {
            throw ApiException.badRequest("Invalid card id.");
        }
        return id;
    }
}
