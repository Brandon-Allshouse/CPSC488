package edu.cpsc488.brainfeed.flashcards;

import edu.cpsc488.brainfeed.ApiException;
import edu.cpsc488.brainfeed.RequestLimit;
import edu.cpsc488.brainfeed.auth.AuthController;
import edu.cpsc488.brainfeed.auth.User;
import edu.cpsc488.brainfeed.feed.FeedController;
import edu.cpsc488.brainfeed.feed.NumberInput;
import io.javalin.config.RoutesConfig;
import io.javalin.http.Context;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/**
 * The shared flashcard sets ("Flashcards API" in docs/api.md):
 * <ul>
 *   <li>GET /api/videos/{youtubeId}/flashcards: a video's cards</li>
 *   <li>GET /api/readings/{readingId}/flashcards: a Quick read's cards, by its reading id</li>
 * </ul>
 * Public like the summaries, so guests can read and flip cards too; only saving them to a deck
 * needs a login ({@link DeckController}). Asking for a set that doesn't exist yet starts writing
 * it; {@link FlashcardGenerator} keeps that bounded.
 */
public class FlashcardController {

    static final String READING_NOT_FOUND = "Quick read not found.";

    private final FlashcardGenerator generator;
    private final DeckRepository decks;
    private final Function<Context, Optional<User>> currentUser;
    // Polled every few seconds while a set is written, like the summaries. This only stops a
    // flood; new sets have their own per-IP and daily limits in the generator.
    private final RequestLimit limit = RequestLimit.perIp("flashcards_reads_rate_limited",
            FeedController.READS_PER_IP_PER_MINUTE, FeedController.SLOW_DOWN);

    /** Wired up in App; the user (for the "saved" marks) comes from the session cookie. */
    public FlashcardController(FlashcardGenerator generator, DeckRepository decks, AuthController auth) {
        this(generator, decks, auth::currentUser);
    }

    /** Lets tests stand in for the session lookup. */
    FlashcardController(FlashcardGenerator generator, DeckRepository decks,
                        Function<Context, Optional<User>> currentUser) {
        this.generator = generator;
        this.decks = decks;
        this.currentUser = currentUser;
    }

    /** Adds the two set routes. */
    public void register(RoutesConfig routes) {
        routes.get("/api/videos/{youtubeId}/flashcards", this::handleVideo);
        routes.get("/api/readings/{readingId}/flashcards", this::handleReading);
    }

    /** GET /api/videos/{youtubeId}/flashcards: the cards, or a status while they're written. */
    private void handleVideo(Context ctx) {
        limit.checkIp(ctx);
        String youtubeId = FeedController.checkYoutubeId(ctx.pathParam("youtubeId"));
        FlashcardGenerator.Result result = generator.request(FlashcardSource.video(youtubeId), ctx.ip());
        if (result.status() == FlashcardGenerator.Status.NOT_FOUND) {
            throw ApiException.notFound(FeedController.VIDEO_NOT_FOUND);
        }
        ctx.json(body(result, currentUser.apply(ctx)));
    }

    /** GET /api/readings/{readingId}/flashcards: the same for a Quick read people can see. */
    private void handleReading(Context ctx) {
        limit.checkIp(ctx);
        long readingId = parseReadingId(ctx.pathParam("readingId"));
        FlashcardGenerator.Result result = generator.request(FlashcardSource.reading(readingId), ctx.ip());
        if (result.status() == FlashcardGenerator.Status.NOT_FOUND) {
            throw ApiException.notFound(READING_NOT_FOUND);
        }
        ctx.json(body(result, currentUser.apply(ctx)));
    }

    /**
     * The response: the status, and for a ready set its title, what it was written from and the
     * cards, each marked saved if it's already in the signed-in user's deck. Every string on a
     * card came from the LLM (checked by FlashcardParser), so the page shows it as plain text.
     */
    Map<String, Object> body(FlashcardGenerator.Result result, Optional<User> user) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", result.status().name().toLowerCase(Locale.ROOT));
        body.put("signedIn", user.isPresent());
        FlashcardRepository.SavedSet set = result.set();
        if (set != null) {
            Set<Long> saved = user.isEmpty() ? Set.of()
                    : decks.savedAmong(user.get().id(), set.cards().stream().map(FlashcardRepository.SavedCard::id).toList());
            body.put("title", set.title());
            body.put("source", set.source());
            List<Map<String, Object>> cards = set.cards().stream()
                    .map(card -> Map.<String, Object>of("id", card.id(), "front", card.front(), "back", card.back(),
                            "saved", saved.contains(card.id())))
                    .toList();
            body.put("cards", cards);
        }
        return body;
    }

    /** A reading id from the URL: plain digits, at least 1, or a 400. */
    static long parseReadingId(String text) {
        Long id = NumberInput.parse(text);
        if (id == null || id < 1 || !text.equals(text.strip())) {
            throw ApiException.badRequest("Invalid reading id.");
        }
        return id;
    }
}
