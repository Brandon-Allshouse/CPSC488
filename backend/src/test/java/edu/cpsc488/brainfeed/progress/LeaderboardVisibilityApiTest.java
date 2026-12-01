package edu.cpsc488.brainfeed.progress;

import com.fasterxml.jackson.databind.JsonNode;
import edu.cpsc488.brainfeed.ApiServer;
import edu.cpsc488.brainfeed.auth.AuthController;
import edu.cpsc488.brainfeed.auth.PasswordHasher;
import edu.cpsc488.brainfeed.auth.PasswordPolicy;
import edu.cpsc488.brainfeed.auth.SessionRepository;
import edu.cpsc488.brainfeed.auth.TestMfa;
import edu.cpsc488.brainfeed.auth.UserRepository;
import edu.cpsc488.brainfeed.db.TestDatabase;
import edu.cpsc488.brainfeed.feed.FeedController;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.http.HttpResponse;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

// "Show me on the leaderboard" over real HTTP, wired like App.java against a real database.
class LeaderboardVisibilityApiTest {

    static final String PATH = "/api/me/leaderboard-visibility";
    static final String REGISTER = "{\"email\":\"test@sru.edu\",\"username\":\"testuser\",\"password\":\"quiet lemon river walk\"}";

    ApiServer server;
    String video;

    @BeforeEach
    void setUp() {
        TestDatabase.reset();
        var data = TestDatabase.get();
        AuthController auth = new AuthController(new UserRepository(data),
                new SessionRepository(data, Duration.ofDays(7), Duration.ofHours(24)),
                new PasswordHasher(new byte[32], 2), new PasswordPolicy(password -> false), TestMfa.service(data), false);
        LeaderboardController leaderboard = new LeaderboardController(new LeaderboardRepository(data), auth);
        server = new ApiServer(routes -> {
            auth.register(routes);
            leaderboard.register(routes);
        });
        video = "video000001";
        TestDatabase.addVideo(video, TestDatabase.topicId("Math"));
        QuizApiTest.addQuiz(video);
    }

    @AfterEach
    void stop() {
        server.close();
    }

    private void earnPoints(String username) {
        long id = TestDatabase.number("SELECT id FROM users WHERE username = ?", username);
        TestDatabase.exec("INSERT INTO quiz_attempts (user_id, youtube_id, question_index, choice, correct, points) "
                + "VALUES (?, ?, 0, 1, true, 10)", id, video);
    }

    @Test
    void guestsHaveNoSetting() {
        assertEquals(401, server.get(PATH).statusCode());
        assertEquals(401, server.send("PUT", PATH, "{\"showOnLeaderboard\":false}").statusCode());
        assertFalse(server.json(server.get("/api/leaderboard")).get("hidden").asBoolean());
    }

    @Test
    void itsOnUntilTurnedOff() {
        server.send("POST", "/api/auth/register", REGISTER);
        assertTrue(server.json(server.get(PATH)).get("showOnLeaderboard").asBoolean());

        HttpResponse<String> off = server.send("PUT", PATH, "{\"showOnLeaderboard\":false}");
        assertEquals(200, off.statusCode());
        assertFalse(server.json(off).get("showOnLeaderboard").asBoolean());
        assertFalse(server.json(server.get(PATH)).get("showOnLeaderboard").asBoolean());

        assertTrue(server.json(server.send("PUT", PATH, "{\"showOnLeaderboard\":true}")).get("showOnLeaderboard").asBoolean());
    }

    @Test
    void onlyTrueOrFalseIsAccepted() {
        server.send("POST", "/api/auth/register", REGISTER);
        for (String body : new String[]{"{}", "{\"showOnLeaderboard\":\"false\"}", "{\"showOnLeaderboard\":0}",
                "{\"showOnLeaderboard\":null}", "{\"showOnLeaderboard\":false,\"userId\":1}"}) {
            assertEquals(400, server.send("PUT", PATH, body).statusCode(), body);
        }
        assertTrue(server.json(server.get(PATH)).get("showOnLeaderboard").asBoolean());
    }

    @Test
    void flippingTheSwitchTooFastIsLimited() {
        server.send("POST", "/api/auth/register", REGISTER);
        for (int i = 0; i < FeedController.WRITES_PER_USER_PER_MINUTE; i++) {
            assertEquals(200, server.send("PUT", PATH, "{\"showOnLeaderboard\":" + (i % 2 == 0) + "}").statusCode());
        }
        assertEquals(429, server.send("PUT", PATH, "{\"showOnLeaderboard\":true}").statusCode());
        // reading the setting isn't a change, so it still works
        assertEquals(200, server.get(PATH).statusCode());
    }

    @Test
    void aHiddenUserSeesTheirPlaceButOthersDont() {
        server.send("POST", "/api/auth/register", REGISTER);
        earnPoints("testuser");
        server.send("PUT", PATH, "{\"showOnLeaderboard\":false}");

        JsonNode own = server.json(server.get("/api/leaderboard"));
        assertTrue(own.get("hidden").asBoolean());
        assertEquals(1, own.get("allTime").get("you").get("rank").asInt());
        assertEquals("testuser", own.get("allTime").get("top").get(0).get("username").asText());

        server.clearCookies();
        HttpResponse<String> guest = server.get("/api/leaderboard");
        assertEquals(0, server.json(guest).get("allTime").get("top").size());
        assertFalse(guest.body().contains("testuser"));
    }
}
