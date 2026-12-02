package edu.cpsc488.brainfeed.topics;

import com.fasterxml.jackson.databind.JsonNode;
import edu.cpsc488.brainfeed.ApiServer;
import edu.cpsc488.brainfeed.admin.AdminController;
import edu.cpsc488.brainfeed.admin.AdminRepository;
import edu.cpsc488.brainfeed.auth.AuthController;
import edu.cpsc488.brainfeed.auth.PasswordHasher;
import edu.cpsc488.brainfeed.auth.PasswordPolicy;
import edu.cpsc488.brainfeed.auth.SessionRepository;
import edu.cpsc488.brainfeed.auth.TestMfa;
import edu.cpsc488.brainfeed.auth.UserRepository;
import edu.cpsc488.brainfeed.db.TestDatabase;
import edu.cpsc488.brainfeed.feed.FeedController;
import edu.cpsc488.brainfeed.feed.TopicRepository;
import edu.cpsc488.brainfeed.feed.VideoRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.http.HttpResponse;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

// SECURITY.md gap 17 over real HTTP: a typed topic is only seen by its followers until the AI
// review passes it or an admin approves it. Reviews don't run here (see TopicReviewerTest), so
// every new topic stays waiting until the test approves it.
class TopicVisibilityApiTest {

    static final String PASSWORD = "quiet lemon river walk";

    ApiServer server;

    @BeforeEach
    void setUp() {
        TestDatabase.reset();
        var data = TestDatabase.get();
        AuthController auth = new AuthController(new UserRepository(data),
                new SessionRepository(data, Duration.ofDays(7), Duration.ofHours(24)),
                new PasswordHasher(new byte[32], 2), new PasswordPolicy(password -> false), TestMfa.service(data), false);
        AiTopicRepository repository = new AiTopicRepository(data);
        TopicReviewer reviewer = new TopicReviewer(repository, new TopicReviewerTest.FakeLlm(), task -> { });
        FeedController.MissingVideoFetcher noFetch = ids -> false;
        server = new ApiServer(routes -> {
            auth.register(routes);
            new TopicFinderController(new TopicFinder(repository), reviewer, noFetch, auth).register(routes);
            new FeedController(new TopicRepository(data), new VideoRepository(data), auth, noFetch).register(routes);
            new AdminController(new AdminRepository(data), auth).register(routes);
        });
        signUp("testuser");
    }

    @AfterEach
    void stop() {
        server.close();
    }

    private void signUp(String username) {
        server.clearCookies();
        HttpResponse<String> response = server.send("POST", "/api/auth/register", "{\"email\":\"" + username
                + "@sru.edu\",\"username\":\"" + username + "\",\"password\":\"" + PASSWORD + "\"}");
        assertEquals(201, response.statusCode(), response.body());
    }

    private JsonNode add(String name) {
        HttpResponse<String> response = server.send("POST", "/api/me/topics", "{\"name\":\"" + name + "\"}");
        assertTrue(response.statusCode() == 200 || response.statusCode() == 201, response.body());
        return server.json(response).get("topic");
    }

    /** The topic with this id in GET /api/topics, or null if this viewer isn't shown it. */
    private JsonNode listed(int topicId) {
        for (JsonNode topic : server.json(server.get("/api/topics")).get("topics")) {
            if (topic.get("id").asInt() == topicId) {
                return topic;
            }
        }
        return null;
    }

    @Test
    void theCreatorSeesTheirNewTopicMarkedAsWaiting() {
        JsonNode topic = add("Comet Tails");
        assertTrue(topic.get("waiting").asBoolean());
        JsonNode mine = listed(topic.get("id").asInt());
        assertTrue(mine.get("waiting").asBoolean());
        assertEquals(200, server.get("/api/feed?topics=" + topic.get("id").asInt()).statusCode());
    }

    @Test
    void nobodyElseSeesItOrCanUseItsId() {
        int comets = add("Comet Tails").get("id").asInt();
        signUp("otheruser");
        assertEquals(null, listed(comets));
        // a guessed id looks like one that doesn't exist, for the feed and for saving interests
        HttpResponse<String> feed = server.get("/api/feed?topics=" + comets);
        assertEquals(400, feed.statusCode());
        assertTrue(feed.body().contains("Unknown topic."));
        assertEquals(400, server.send("PUT", "/api/me/interests", "{\"topicIds\":[" + comets + "]}").statusCode());
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM user_interests WHERE topic_id = ? AND user_id = "
                + "(SELECT id FROM users WHERE username = 'otheruser')", comets));

        server.clearCookies();
        assertEquals(null, listed(comets));
        assertEquals(400, server.get("/api/feed?topics=" + comets).statusCode());
        // the name never shows up anywhere a guest can read
        assertFalse(server.get("/api/topics").body().contains("Comet Tails"));
    }

    @Test
    void someoneTypingTheSameNameJoinsTheWaitingTopic() {
        int comets = add("Comet Tails").get("id").asInt();
        signUp("otheruser");
        JsonNode joined = add("comet tail");
        assertEquals(comets, joined.get("id").asInt());
        assertTrue(joined.get("waiting").asBoolean());
        // now they follow it, so they see it too
        assertTrue(listed(comets).get("waiting").asBoolean());
    }

    @Test
    void aTypoNeverRevealsAWaitingTopic() {
        int comets = add("Comet Tails").get("id").asInt();
        signUp("otheruser");
        HttpResponse<String> response = server.send("POST", "/api/me/topics", "{\"name\":\"Comet Taels\"}");
        assertEquals(201, response.statusCode(), response.body());
        assertNotEquals(comets, server.json(response).get("topic").get("id").asInt());
        assertFalse(response.body().contains("Comet Tails"));
    }

    @Test
    void anAdminSeesWaitingTopicsFirstAndApprovingListsThemForEveryone() {
        int comets = add("Comet Tails").get("id").asInt();
        signUp("testadmin");
        TestDatabase.makeAdmin(TestDatabase.number("SELECT id FROM users WHERE username = 'testadmin'"));
        JsonNode first = server.json(server.get("/api/admin/topics")).get("topics").get(0);
        assertEquals(comets, first.get("id").asInt());
        assertEquals("waiting", first.get("status").asText());

        assertEquals(404, server.send("POST", "/api/admin/topics/99999/approve", null).statusCode());
        assertEquals(400, server.send("POST", "/api/admin/topics/abc/approve", null).statusCode());
        assertEquals(204, server.send("POST", "/api/admin/topics/" + comets + "/approve", null).statusCode());
        // a second approve has nothing to do
        assertEquals(404, server.send("POST", "/api/admin/topics/" + comets + "/approve", null).statusCode());
        assertEquals("listed", server.json(server.get("/api/admin/topics")).get("topics").get(0).get("status").asText());

        server.clearCookies();
        assertFalse(listed(comets).get("waiting").asBoolean());
        assertEquals(200, server.get("/api/feed?topics=" + comets).statusCode());
    }

    @Test
    void approvingIsAdminOnly() {
        int comets = add("Comet Tails").get("id").asInt();
        assertEquals(403, server.send("POST", "/api/admin/topics/" + comets + "/approve", null).statusCode());
        server.clearCookies();
        assertEquals(401, server.send("POST", "/api/admin/topics/" + comets + "/approve", null).statusCode());
        assertEquals("f", TestDatabase.text("SELECT listed FROM topics WHERE id = ?", comets));
    }
}
