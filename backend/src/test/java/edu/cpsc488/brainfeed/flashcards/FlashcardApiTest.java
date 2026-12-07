package edu.cpsc488.brainfeed.flashcards;

import com.fasterxml.jackson.databind.JsonNode;
import edu.cpsc488.brainfeed.ApiServer;
import edu.cpsc488.brainfeed.admin.AdminController;
import edu.cpsc488.brainfeed.admin.AdminRepository;
import edu.cpsc488.brainfeed.auth.AuthController;
import edu.cpsc488.brainfeed.auth.PasswordHasher;
import edu.cpsc488.brainfeed.auth.PasswordPolicy;
import edu.cpsc488.brainfeed.auth.SecurityLog;
import edu.cpsc488.brainfeed.auth.SecurityLogFile;
import edu.cpsc488.brainfeed.auth.SessionRepository;
import edu.cpsc488.brainfeed.auth.TestMfa;
import edu.cpsc488.brainfeed.auth.UserRepository;
import edu.cpsc488.brainfeed.db.TestDatabase;
import edu.cpsc488.brainfeed.feed.FeedController;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

// The flashcard routes over real HTTP, wired like App.java against a real database. The sets are
// saved straight through the repository, as FlashcardWriter would.
class FlashcardApiTest {

    static final String DECK = "/api/me/flashcards";
    static final String REGISTER = "{\"email\":\"test@sru.edu\",\"username\":\"testuser\",\"password\":\"quiet lemon river walk\"}";
    static final String REGISTER_OTHER = "{\"email\":\"other@sru.edu\",\"username\":\"otheruser\",\"password\":\"quiet lemon river walk\"}";
    static final String GOT_IT = "{\"result\":\"got_it\"}";
    static final String STILL_LEARNING = "{\"result\":\"still_learning\"}";

    @TempDir
    Path folder;

    ApiServer server;
    int space;
    long reading;
    String feedCards;

    @BeforeEach
    void setUp() {
        TestDatabase.reset();
        var data = TestDatabase.get();
        AuthController auth = new AuthController(new UserRepository(data),
                new SessionRepository(data, Duration.ofDays(7), Duration.ofHours(24)),
                new PasswordHasher(new byte[32], 2), new PasswordPolicy(password -> false), TestMfa.service(data), false);
        FlashcardRepository sets = new FlashcardRepository(data);
        DeckRepository decks = new DeckRepository(data);
        AdminController admin = new AdminController(new AdminRepository(data), auth);
        server = new ApiServer(routes -> {
            auth.register(routes);
            admin.register(routes);
            new FlashcardController(sets, decks, auth).register(routes);
            new DeckController(decks, auth).register(routes);
            new FlashcardAdminController(sets, admin).register(routes);
        });
        space = TestDatabase.topicId("Space");
        reading = FlashcardRepositoryTest.addReading(space, "wikibooks");
        sets.save(reading, "Outer space", FlashcardRepositoryTest.cards(6), "m");
        feedCards = "/api/flashcards?topics=" + space + "&seed=1";
    }

    @AfterEach
    void stop() {
        server.close();
    }

    /** The feed's cards for Space. */
    private JsonNode cards() {
        HttpResponse<String> response = server.get(feedCards);
        assertEquals(200, response.statusCode(), response.body());
        return server.json(response);
    }

    private List<Long> cardIds(JsonNode body) {
        List<Long> ids = new ArrayList<>();
        body.get("cards").forEach(card -> ids.add(card.get("id").asLong()));
        return ids;
    }

    private HttpResponse<String> add(List<Long> ids) {
        return server.send("POST", DECK, "{\"cardIds\":" + ids + "}");
    }

    private HttpResponse<String> review(long cardId, String body) {
        return server.send("POST", DECK + "/" + cardId + "/review", body);
    }

    private JsonNode deck() {
        HttpResponse<String> response = server.get(DECK);
        assertEquals(200, response.statusCode(), response.body());
        return server.json(response);
    }

    @Test
    void guestsGetTheFeedsCardsWithTheirSourceCredited() {
        JsonNode body = cards();
        assertFalse(body.get("signedIn").asBoolean());
        assertEquals(6, body.get("cards").size());
        JsonNode card = body.get("cards").get(0);
        assertEquals("Space", card.get("topicName").asText());
        assertEquals(space, card.get("topicId").asInt());
        assertEquals("wikibooks", card.get("source").asText());
        assertEquals("Wikibooks", card.get("sourceName").asText());
        assertEquals("CC BY-SA 4.0", card.get("license").asText());
        assertTrue(card.get("licenseUrl").asText().startsWith("https://creativecommons.org/"));
        assertEquals("Outer space", card.get("title").asText());
        assertTrue(card.get("url").asText().startsWith("https://en.wikibooks.org/?curid="));
        assertFalse(card.get("saved").asBoolean());
        // its reading has no picture: sent as null
        assertTrue(card.get("image").isNull());
        // nothing about any user is in it
        assertFalse(card.has("userId") || body.has("user"));
    }

    @Test
    void theSameSeedGivesTheSameOrderAndPagesDontOverlap() {
        List<Long> all = cardIds(cards());
        assertEquals(all, cardIds(cards()));
        List<Long> first = cardIds(server.json(server.get(feedCards + "&limit=4&page=0")));
        List<Long> second = cardIds(server.json(server.get(feedCards + "&limit=4&page=1")));
        assertEquals(4, first.size());
        assertEquals(2, second.size());
        assertTrue(second.stream().noneMatch(first::contains));
        assertEquals(all.subList(0, 4), first);
    }

    @Test
    void topicsWithoutCardsGetAnEmptyList() {
        JsonNode body = server.json(server.get("/api/flashcards?topics=" + TestDatabase.topicId("History")));
        assertEquals(0, body.get("cards").size());
        assertEquals(0, server.json(server.get("/api/flashcards?topics=999999")).get("cards").size());
    }

    @Test
    void badQueriesAreA400() {
        for (String query : List.of("", "?topics=", "?topics=abc", "?topics=1,,2", "?topics=1&seed=x",
                "?topics=1&page=-1", "?topics=1&page=21", "?topics=1&limit=0", "?topics=1&limit=41",
                "?topics=1&limit=1.5")) {
            assertEquals(400, server.get("/api/flashcards" + query).statusCode(), query);
        }
        StringBuilder tooMany = new StringBuilder("1");
        for (int i = 2; i <= FeedController.MAX_TOPICS_PER_REQUEST + 1; i++) {
            tooMany.append(',').append(i);
        }
        assertEquals(400, server.get("/api/flashcards?topics=" + tooMany).statusCode());
    }

    @Test
    void theOldPerVideoAndPerReadingRoutesAreGone() {
        assertEquals(404, server.get("/api/videos/video000001/flashcards").statusCode());
        assertEquals(404, server.get("/api/readings/" + reading + "/flashcards").statusCode());
    }

    @Test
    void guestsCantSaveOrReview() {
        List<Long> ids = cardIds(cards());
        assertEquals(401, add(ids).statusCode());
        assertEquals(401, server.get(DECK).statusCode());
        assertEquals(401, review(ids.get(0), GOT_IT).statusCode());
        assertEquals(401, server.send("DELETE", DECK + "/" + ids.get(0), null).statusCode());
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM user_flashcards"));
    }

    @Test
    void savingReviewingAndRemovingCards() {
        List<Long> ids = cardIds(cards());
        server.send("POST", "/api/auth/register", REGISTER);

        HttpResponse<String> added = add(ids);
        assertEquals(200, added.statusCode(), added.body());
        assertEquals(6, server.json(added).get("added").asInt());
        assertEquals(6, server.json(added).get("total").asInt());
        // the feed now marks them saved, for this user only
        JsonNode body = cards();
        assertTrue(body.get("signedIn").asBoolean());
        body.get("cards").forEach(card -> assertTrue(card.get("saved").asBoolean()));

        JsonNode deck = deck();
        assertEquals(6, deck.get("total").asInt());
        assertEquals(6, deck.get("due").asInt());
        assertEquals(500, deck.get("max").asInt());
        assertEquals(6, deck.get("boxes").get(0).asInt());
        assertTrue(deck.get("nextDueAt").isNull());
        JsonNode first = deck.get("cards").get(0);
        assertEquals(reading, first.get("readingId").asLong());
        assertEquals("Wikibooks", first.get("sourceName").asText());
        assertEquals("Space", first.get("topicName").asText());
        assertFalse(first.has("youtubeId"));
        assertTrue(first.get("due").asBoolean());

        HttpResponse<String> gotIt = review(ids.get(0), GOT_IT);
        assertEquals(200, gotIt.statusCode(), gotIt.body());
        assertEquals(2, server.json(gotIt).get("box").asInt());
        // not due again for two days
        assertEquals(409, review(ids.get(0), GOT_IT).statusCode());
        HttpResponse<String> learning = review(ids.get(1), STILL_LEARNING);
        assertEquals(1, server.json(learning).get("box").asInt());
        deck = deck();
        assertEquals(4, deck.get("due").asInt());
        assertFalse(deck.get("nextDueAt").isNull());

        assertEquals(204, server.send("DELETE", DECK + "/" + ids.get(2), null).statusCode());
        assertEquals(404, server.send("DELETE", DECK + "/" + ids.get(2), null).statusCode());
        assertEquals(5, deck().get("total").asInt());
        // adding a card that's already in the deck adds nothing
        assertEquals(0, server.json(add(ids.subList(0, 1))).get("added").asInt());

        // someone else sees the same cards, not marked as theirs
        server.clearCookies();
        server.send("POST", "/api/auth/register", REGISTER_OTHER);
        cards().get("cards").forEach(card -> assertFalse(card.get("saved").asBoolean()));
    }

    @Test
    void someoneElsesCardsCantBeReviewedOrRemoved() {
        List<Long> ids = cardIds(cards());
        server.send("POST", "/api/auth/register", REGISTER);
        add(ids);
        server.clearCookies();
        server.send("POST", "/api/auth/register", REGISTER_OTHER);
        assertEquals(0, deck().get("total").asInt());
        assertEquals(404, review(ids.get(0), GOT_IT).statusCode());
        assertEquals(404, server.send("DELETE", DECK + "/" + ids.get(0), null).statusCode());
        assertEquals(6, TestDatabase.number("SELECT count(*) FROM user_flashcards"));
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM user_flashcards WHERE reviewed_at IS NOT NULL"));
    }

    @Test
    void badBodiesAndIdsAreA400() {
        List<Long> ids = cardIds(cards());
        server.send("POST", "/api/auth/register", REGISTER);
        for (String body : List.of("{}", "{\"cardIds\":[]}", "{\"cardIds\":\"1\"}", "{\"cardIds\":[\"1\"]}",
                "{\"cardIds\":[1.5]}", "{\"cardIds\":[0]}", "{\"cardIds\":[-3]}", "{\"cardIds\":[null]}",
                "{\"cardIds\":[1,2,3,4,5,6,7,8,9,10,11]}", "{\"cardIds\":[1],\"userId\":2}", "{\"cardIds\":[1]}{}",
                "not json")) {
            assertEquals(400, server.send("POST", DECK, body).statusCode(), body);
        }
        for (String body : List.of("{}", "{\"result\":\"easy\"}", "{\"result\":true}", "{\"result\":\"got_it\",\"box\":5}",
                "{\"result\":\"GOT_IT\"}")) {
            assertEquals(400, review(ids.get(0), body).statusCode(), body);
        }
        for (String bad : List.of("abc", "0", "-1", "1.5")) {
            assertEquals(400, server.send("POST", DECK + "/" + bad + "/review", GOT_IT).statusCode(), bad);
            assertEquals(400, server.send("DELETE", DECK + "/" + bad, null).statusCode(), bad);
        }
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM user_flashcards"));
    }

    @Test
    void cardsThatNoLongerExistAreA404() {
        server.send("POST", "/api/auth/register", REGISTER);
        assertEquals(404, add(List.of(999_999_999L)).statusCode());
        assertEquals(404, review(999_999_999L, GOT_IT).statusCode());
    }

    @Test
    void aFullDeckIsA409() {
        List<Long> ids = cardIds(cards());
        server.send("POST", "/api/auth/register", REGISTER);
        FlashcardRepositoryTest.fillDeck(TestDatabase.number("SELECT id FROM users WHERE username = 'testuser'"),
                DeckRepository.MAX_CARDS);
        HttpResponse<String> full = add(ids);
        assertEquals(409, full.statusCode());
        assertEquals(DeckController.DECK_FULL, server.json(full).get("error").asText());
        assertEquals(DeckRepository.MAX_CARDS, deck().get("total").asInt());
    }

    @Test
    void writesNeedJsonFromOurSite() {
        List<Long> ids = cardIds(cards());
        server.send("POST", "/api/auth/register", REGISTER);
        HttpResponse<String> form = server.send(server.builder(DECK)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString("cardIds=1")));
        assertEquals(415, form.statusCode());
        HttpResponse<String> crossSite = server.send(server.builder(DECK)
                .header("Content-Type", "application/json")
                .header("Origin", "https://evil.example")
                .POST(HttpRequest.BodyPublishers.ofString("{\"cardIds\":" + ids + "}")));
        assertEquals(403, crossSite.statusCode());
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM user_flashcards"));
    }

    @Test
    void tooManyChangesGetA429AndALogLine() {
        SecurityLogFile file = new SecurityLogFile(folder.resolve("security.log"), 1_000_000);
        // SecurityLog is static, like in App; undone below so other tests don't write here
        SecurityLog.writeTo(file);
        try {
            List<Long> ids = cardIds(cards());
            server.send("POST", "/api/auth/register", REGISTER);
            // bad requests count too, since the limit is checked before the input
            for (int i = 0; i < FeedController.WRITES_PER_USER_PER_MINUTE; i++) {
                server.send("POST", DECK, "{}");
            }
            assertEquals(429, add(ids).statusCode());
            assertEquals(0, TestDatabase.number("SELECT count(*) FROM user_flashcards"));
            assertTrue(file.readRecent(20).stream()
                    .anyMatch(e -> e.event().equals("flashcard_deck_writes_rate_limited") && e.outcome().equals("failure")));
        } finally {
            SecurityLog.writeTo(null);
        }
    }

    @Test
    void tooManyFeedCardReadsGetA429() {
        int[] byStatus = new int[600];
        int sent = FeedController.READS_PER_IP_PER_MINUTE + 5;
        // junk counts too, since the limit is checked before the query is read
        for (int i = 0; i < sent; i++) {
            byStatus[server.get("/api/flashcards?topics=abc").statusCode()]++;
        }
        ApiServer.assertGetBurstLimited(byStatus, 400, FeedController.READS_PER_IP_PER_MINUTE, sent, "flashcards");
    }

    @Test
    void adminsCanSeeAndRewriteASet() {
        List<Long> ids = cardIds(cards());
        server.send("POST", "/api/auth/register", REGISTER);
        long admin = TestDatabase.number("SELECT id FROM users WHERE username = 'testuser'");
        TestDatabase.makeAdmin(admin);
        add(ids);

        HttpResponse<String> list = server.get("/api/admin/flashcards?q=outer");
        assertEquals(200, list.statusCode(), list.body());
        JsonNode first = server.json(list).get("sets").get(0);
        assertEquals(6, first.get("cards").size());
        assertEquals(1, first.get("savedBy").asInt());
        assertEquals(reading, first.get("readingId").asLong());
        assertEquals("Wikibooks", first.get("sourceName").asText());
        long setId = first.get("id").asLong();
        assertEquals(0, server.json(server.get("/api/admin/flashcards?q=nothing")).get("sets").size());

        String rewrite = "/api/admin/flashcards/" + setId + "/rewrite";
        assertEquals(400, server.send("POST", rewrite, "{\"reason\":\" \"}").statusCode());
        assertEquals(400, server.send("POST", rewrite, "{\"reason\":\"x\",\"extra\":1}").statusCode());
        assertEquals(400, server.send("POST", "/api/admin/flashcards/abc/rewrite", "{\"reason\":\"x\"}").statusCode());
        assertEquals(204, server.send("POST", rewrite, "{\"reason\":\"Wrong answers\"}").statusCode());
        assertEquals(404, server.send("POST", rewrite, "{\"reason\":\"Wrong answers\"}").statusCode());
        assertEquals(0, deck().get("total").asInt());
        assertEquals(0, cards().get("cards").size());
        assertEquals(1, TestDatabase.number("SELECT count(*) FROM admin_actions WHERE action = 'rewrite_flashcards'"));
    }
}
