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
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

// The flashcard routes over real HTTP, wired like App.java against a real database. The model is a
// fake that answers right away, on the request's own thread.
class FlashcardApiTest {

    static final String VIDEO = "video000001";
    static final String VIDEO_CARDS = "/api/videos/" + VIDEO + "/flashcards";
    static final String DECK = "/api/me/flashcards";
    static final String REGISTER = "{\"email\":\"test@sru.edu\",\"username\":\"testuser\",\"password\":\"quiet lemon river walk\"}";
    static final String REGISTER_OTHER = "{\"email\":\"other@sru.edu\",\"username\":\"otheruser\",\"password\":\"quiet lemon river walk\"}";
    static final String GOT_IT = "{\"result\":\"got_it\"}";
    static final String STILL_LEARNING = "{\"result\":\"still_learning\"}";

    @TempDir
    Path folder;

    ApiServer server;
    int space;
    final FlashcardGeneratorTest.FakeLlm llm = new FlashcardGeneratorTest.FakeLlm();

    @BeforeEach
    void setUp() {
        TestDatabase.reset();
        var data = TestDatabase.get();
        AuthController auth = new AuthController(new UserRepository(data),
                new SessionRepository(data, Duration.ofDays(7), Duration.ofHours(24)),
                new PasswordHasher(new byte[32], 2), new PasswordPolicy(password -> false), TestMfa.service(data), false);
        FlashcardRepository sets = new FlashcardRepository(data);
        DeckRepository decks = new DeckRepository(data);
        FlashcardGenerator generator = new FlashcardGenerator(sets, llm, id -> Optional.empty(),
                id -> Optional.of("Stars are huge balls of hot gas."), Runnable::run);
        AdminController admin = new AdminController(new AdminRepository(data), auth);
        server = new ApiServer(routes -> {
            auth.register(routes);
            admin.register(routes);
            new FlashcardController(generator, decks, auth).register(routes);
            new DeckController(decks, auth).register(routes);
            new FlashcardAdminController(sets, admin).register(routes);
        });
        space = TestDatabase.topicId("Space");
        TestDatabase.addVideo(VIDEO, space);
    }

    @AfterEach
    void stop() {
        server.close();
    }

    /** The video's cards, written on the first request (the fake model is instant). */
    private JsonNode videoCards() {
        server.get(VIDEO_CARDS);
        HttpResponse<String> response = server.get(VIDEO_CARDS);
        assertEquals(200, response.statusCode(), response.body());
        return server.json(response);
    }

    private List<Long> cardIds(JsonNode set) {
        List<Long> ids = new ArrayList<>();
        set.get("cards").forEach(card -> ids.add(card.get("id").asLong()));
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
    void guestsGetCardsWrittenAndCanReadThem() {
        HttpResponse<String> first = server.get(VIDEO_CARDS);
        assertEquals(200, first.statusCode());
        // the fake model wrote them during the request; a real one says pending first
        assertEquals("pending", server.json(first).get("status").asText());
        JsonNode set = videoCards();
        assertEquals("ready", set.get("status").asText());
        assertFalse(set.get("signedIn").asBoolean());
        assertEquals("Video " + VIDEO, set.get("title").asText());
        assertEquals("description", set.get("source").asText());
        assertEquals(6, set.get("cards").size());
        JsonNode card = set.get("cards").get(0);
        assertEquals("Photosynthesis", card.get("front").asText());
        assertFalse(card.get("saved").asBoolean());
        // written once, shared after that
        assertEquals(1, llm.prompts.size());
        videoCards();
        assertEquals(1, llm.prompts.size());
    }

    @Test
    void guestsCantSaveOrReview() {
        List<Long> ids = cardIds(videoCards());
        assertEquals(401, add(ids).statusCode());
        assertEquals(401, server.get(DECK).statusCode());
        assertEquals(401, review(ids.get(0), GOT_IT).statusCode());
        assertEquals(401, server.send("DELETE", DECK + "/" + ids.get(0), null).statusCode());
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM user_flashcards"));
    }

    @Test
    void unknownSourcesAreA404AndBadIdsA400() {
        assertEquals(404, server.get("/api/videos/video000002/flashcards").statusCode());
        assertEquals(400, server.get("/api/videos/bad!/flashcards").statusCode());
        assertEquals(404, server.get("/api/readings/999999999/flashcards").statusCode());
        for (String bad : List.of("0", "-1", "abc", "1.5", "99999999999999999999")) {
            assertEquals(400, server.get("/api/readings/" + bad + "/flashcards").statusCode(), bad);
        }
        assertTrue(llm.prompts.isEmpty());
    }

    @Test
    void aQuickReadGetsItsOwnCards() {
        long reading = FlashcardRepositoryTest.addReading(space, "wikibooks");
        String path = "/api/readings/" + reading + "/flashcards";
        server.get(path);
        JsonNode set = server.json(server.get(path));
        assertEquals("ready", set.get("status").asText());
        assertEquals("reading", set.get("source").asText());
        assertEquals("Outer space", set.get("title").asText());
        assertTrue(llm.prompts.get(0).contains("Kind: article"));

        assertTrue(llm.prompts.get(0).contains("From: Wikibooks"));

        // hidden by an admin: gone for everyone
        TestDatabase.exec("UPDATE topic_readings SET hidden = true WHERE id = ?", reading);
        assertEquals(404, server.get(path).statusCode());
    }

    @Test
    void aReadingRefreshedWithAnotherItemGetsNewCards() {
        long reading = FlashcardRepositoryTest.addReading(space);
        String path = "/api/readings/" + reading + "/flashcards";
        server.get(path);
        List<Long> first = cardIds(server.json(server.get(path)));
        server.send("POST", "/api/auth/register", REGISTER);
        add(first);

        // the same page, touched up: the cards and the deck stay
        TestDatabase.exec("UPDATE topic_readings SET extract = extract || ' More text.' WHERE id = ?", reading);
        assertEquals(first, cardIds(server.json(server.get(path))));
        assertEquals(6, deck().get("total").asInt());

        // a refresh found another page: the old set and the saved copies go, and new cards are written
        TestDatabase.exec("UPDATE topic_readings SET title = 'Interstellar medium', page_id = 2 WHERE id = ?", reading);
        assertEquals("pending", server.json(server.get(path)).get("status").asText());
        JsonNode fresh = server.json(server.get(path));
        assertEquals("Interstellar medium", fresh.get("title").asText());
        assertTrue(cardIds(fresh).stream().noneMatch(first::contains));
        assertEquals(0, deck().get("total").asInt());
    }

    @Test
    void savingReviewingAndRemovingCards() {
        List<Long> ids = cardIds(videoCards());
        server.send("POST", "/api/auth/register", REGISTER);

        HttpResponse<String> added = add(ids);
        assertEquals(200, added.statusCode(), added.body());
        assertEquals(6, server.json(added).get("added").asInt());
        assertEquals(6, server.json(added).get("total").asInt());
        // the set now marks them saved
        JsonNode set = videoCards();
        assertTrue(set.get("signedIn").asBoolean());
        set.get("cards").forEach(card -> assertTrue(card.get("saved").asBoolean()));

        JsonNode deck = deck();
        assertEquals(6, deck.get("total").asInt());
        assertEquals(6, deck.get("due").asInt());
        assertEquals(500, deck.get("max").asInt());
        assertEquals(6, deck.get("boxes").get(0).asInt());
        assertTrue(deck.get("nextDueAt").isNull());
        JsonNode first = deck.get("cards").get(0);
        assertEquals(VIDEO, first.get("youtubeId").asText());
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
    }

    @Test
    void someoneElsesCardsCantBeReviewedOrRemoved() {
        List<Long> ids = cardIds(videoCards());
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
        List<Long> ids = cardIds(videoCards());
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
        List<Long> ids = cardIds(videoCards());
        server.send("POST", "/api/auth/register", REGISTER);
        long user = TestDatabase.number("SELECT id FROM users WHERE username = 'testuser'");
        // fill the deck with cards from other sets, straight in the database
        TestDatabase.exec("""
                INSERT INTO videos (youtube_id, topic_id, title, channel_title, published_at)
                SELECT 'filler' || lpad(g::text, 5, '0'), ?, 'Filler', 'Test Channel', now()
                FROM generate_series(1, 50) g""", space);
        TestDatabase.exec("INSERT INTO flashcard_sets (youtube_id, source, title, model) "
                + "SELECT youtube_id, 'transcript', 'Filler', 'm' FROM videos WHERE title = 'Filler'");
        TestDatabase.exec("INSERT INTO flashcards (set_id, position, front, back) SELECT s.id, p, 'T' || p, 'M' || p "
                + "FROM flashcard_sets s, generate_series(0, 9) p WHERE s.title = 'Filler'");
        TestDatabase.exec("INSERT INTO user_flashcards (user_id, card_id) SELECT ?, f.id FROM flashcards f "
                + "JOIN flashcard_sets s ON s.id = f.set_id WHERE s.title = 'Filler'", user);
        HttpResponse<String> full = add(ids);
        assertEquals(409, full.statusCode());
        assertEquals(DeckController.DECK_FULL, server.json(full).get("error").asText());
        assertEquals(DeckRepository.MAX_CARDS, deck().get("total").asInt());
    }

    @Test
    void writesNeedJsonFromOurSite() {
        List<Long> ids = cardIds(videoCards());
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
            List<Long> ids = cardIds(videoCards());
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
    void oneIpCanOnlyStartSoManyNewSetsAnHour() {
        for (int i = 0; i <= FlashcardGenerator.NEW_PER_IP_PER_HOUR; i++) {
            TestDatabase.addVideo(String.format("newvid%05d", i), space);
        }
        for (int i = 0; i < FlashcardGenerator.NEW_PER_IP_PER_HOUR; i++) {
            assertEquals("pending", server.json(server.get("/api/videos/" + String.format("newvid%05d", i)
                    + "/flashcards")).get("status").asText());
        }
        String last = "/api/videos/" + String.format("newvid%05d", FlashcardGenerator.NEW_PER_IP_PER_HOUR) + "/flashcards";
        assertEquals("busy", server.json(server.get(last)).get("status").asText());
        // sets already written are still served
        assertEquals("ready", server.json(server.get("/api/videos/newvid00000/flashcards")).get("status").asText());
    }

    @Test
    void adminsCanSeeAndRewriteASet() {
        JsonNode set = videoCards();
        server.send("POST", "/api/auth/register", REGISTER);
        long admin = TestDatabase.number("SELECT id FROM users WHERE username = 'testuser'");
        TestDatabase.makeAdmin(admin);
        add(cardIds(set));

        HttpResponse<String> list = server.get("/api/admin/flashcards?q=video");
        assertEquals(200, list.statusCode(), list.body());
        JsonNode first = server.json(list).get("sets").get(0);
        assertEquals(6, first.get("cards").size());
        assertEquals(1, first.get("savedBy").asInt());
        long setId = first.get("id").asLong();
        assertEquals(0, server.json(server.get("/api/admin/flashcards?q=nothing")).get("sets").size());

        String rewrite = "/api/admin/flashcards/" + setId + "/rewrite";
        assertEquals(400, server.send("POST", rewrite, "{\"reason\":\" \"}").statusCode());
        assertEquals(400, server.send("POST", rewrite, "{\"reason\":\"x\",\"extra\":1}").statusCode());
        assertEquals(400, server.send("POST", "/api/admin/flashcards/abc/rewrite", "{\"reason\":\"x\"}").statusCode());
        assertEquals(204, server.send("POST", rewrite, "{\"reason\":\"Wrong answers\"}").statusCode());
        assertEquals(404, server.send("POST", rewrite, "{\"reason\":\"Wrong answers\"}").statusCode());
        assertEquals(0, deck().get("total").asInt());
        assertEquals(1, TestDatabase.number("SELECT count(*) FROM admin_actions WHERE action = 'rewrite_flashcards'"));
        // the next person to open the video gets a new set
        assertEquals("pending", server.json(server.get(VIDEO_CARDS)).get("status").asText());
        assertEquals(2, llm.prompts.size());
    }
}
