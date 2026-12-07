package edu.cpsc488.brainfeed.flashcards;

import edu.cpsc488.brainfeed.RequestLimit;
import edu.cpsc488.brainfeed.auth.AuthController;
import edu.cpsc488.brainfeed.auth.User;
import edu.cpsc488.brainfeed.feed.FeedController;
import edu.cpsc488.brainfeed.feed.NumberInput;
import io.javalin.config.RoutesConfig;
import io.javalin.http.Context;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/**
 * GET /api/flashcards: shuffled flashcards about the topics a feed is built from, for the feed's
 * Flashcards cards ("Flashcards API" in docs/api.md). Public like the feed and /api/readings, so
 * guests can flip cards too; saving them needs a login ({@link DeckController}). It only reads
 * sets {@link FlashcardWriter} already wrote, so it never starts any model work.
 */
public class FlashcardController {

    // The feed shows a few cards after every few videos, so 40 covers 50+ videos of scrolling.
    static final int MAX_LIMIT = 40;
    static final int DEFAULT_LIMIT = 40;
    // Past this many pages the feed has long run out of videos to put them between.
    static final int MAX_PAGE = 20;

    /** The parsed query: 1-200 topic ids, a seed, a page and how many cards per page. */
    record CardsQuery(Set<Integer> topicIds, long seed, int page, int limit) {
    }

    private final FlashcardRepository sets;
    private final DeckRepository decks;
    private final Function<Context, Optional<User>> currentUser;
    // The feed asks about once per visit, so this is the same generous number as its other reads
    // (see FeedController); it only stops a flood. Counted before the query is even parsed.
    private final RequestLimit limit = RequestLimit.perIp("flashcards_reads_rate_limited",
            FeedController.READS_PER_IP_PER_MINUTE, FeedController.SLOW_DOWN);

    /** Wired up in App; the user (for the "saved" marks) comes from the session cookie. */
    public FlashcardController(FlashcardRepository sets, DeckRepository decks, AuthController auth) {
        this(sets, decks, auth::currentUser);
    }

    /** Lets tests stand in for the session lookup. */
    FlashcardController(FlashcardRepository sets, DeckRepository decks, Function<Context, Optional<User>> currentUser) {
        this.sets = sets;
        this.decks = decks;
        this.currentUser = currentUser;
    }

    /** Adds GET /api/flashcards. */
    public void register(RoutesConfig routes) {
        routes.get("/api/flashcards", this::handleCards);
    }

    /** GET /api/flashcards?topics=1,2&seed=&page=&limit=: one page of cards, shuffled by the seed. */
    private void handleCards(Context ctx) {
        limit.checkIp(ctx);
        CardsQuery query = parseQuery(ctx.queryParam("topics"), ctx.queryParam("seed"), ctx.queryParam("page"),
                ctx.queryParam("limit"));
        List<FlashcardRepository.FeedCard> cards = sets.forTopics(query.topicIds(), query.seed(), query.limit(),
                query.page() * query.limit());
        ctx.json(body(cards, currentUser.apply(ctx)));
    }

    /**
     * The response: the cards, each marked saved if it's already in the signed-in caller's deck
     * (never anyone else's), and whether the caller is signed in, so the page knows whether to
     * offer saving. Card text came from the LLM and titles from the source sites: plain text only.
     */
    Map<String, Object> body(List<FlashcardRepository.FeedCard> cards, Optional<User> user) {
        Set<Long> saved = user.isEmpty() || cards.isEmpty() ? Set.of()
                : decks.savedAmong(user.get().id(), cards.stream().map(FlashcardRepository.FeedCard::id).toList());
        List<Map<String, Object>> list = cards.stream().map(card -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", card.id());
            item.put("front", card.front());
            item.put("back", card.back());
            item.put("topicId", card.topicId());
            item.put("topicName", card.topicName());
            item.put("source", card.source());
            item.put("sourceName", card.sourceName());
            item.put("license", card.license());
            item.put("licenseUrl", card.licenseUrl());
            item.put("title", card.title());
            item.put("url", card.url());
            // the reading's picture with its credit, or null
            item.put("image", card.image());
            item.put("saved", saved.contains(card.id()));
            return item;
        }).toList();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("signedIn", user.isPresent());
        body.put("cards", list);
        return body;
    }

    /**
     * The same topic and seed rules as the feed and /api/readings (see NumberInput), plus an
     * optional page (0 to {@link #MAX_PAGE}) and limit (1 to {@link #MAX_LIMIT}); anything else is
     * a 400 saying what's wrong. Ids that aren't topics just match nothing.
     */
    static CardsQuery parseQuery(String topicsParam, String seedParam, String pageParam, String limitParam) {
        Set<Integer> ids = new LinkedHashSet<>(NumberInput.topicIds(topicsParam));
        long seed = NumberInput.wholeNumber(seedParam, "Seed", 0L);
        int page = NumberInput.wholeNumber(pageParam, "Page", 0, 0, MAX_PAGE);
        int limit = NumberInput.wholeNumber(limitParam, "Limit", DEFAULT_LIMIT, 1, MAX_LIMIT);
        return new CardsQuery(ids, seed, page, limit);
    }
}
