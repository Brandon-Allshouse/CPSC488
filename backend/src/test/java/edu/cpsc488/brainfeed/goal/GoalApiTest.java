package edu.cpsc488.brainfeed.goal;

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
import edu.cpsc488.brainfeed.progress.QuizAttemptRepository;
import edu.cpsc488.brainfeed.study.StudyController;
import edu.cpsc488.brainfeed.study.StudyGenerator;
import edu.cpsc488.brainfeed.study.StudyRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

// The daily goal over real HTTP, wired like App.java (with quiz answers, so a real answer moves the
// count) against a real database.
class GoalApiTest {

    static final String PATH = "/api/me/goal";
    static final String VIDEO = "video000001";
    static final String REGISTER = "{\"email\":\"test@sru.edu\",\"username\":\"testuser\",\"password\":\"quiet lemon river walk\"}";
    static final String REGISTER_OTHER = "{\"email\":\"other@sru.edu\",\"username\":\"otheruser\",\"password\":\"quiet lemon river walk\"}";

    ApiServer server;

    @BeforeEach
    void setUp() {
        TestDatabase.reset();
        var data = TestDatabase.get();
        AuthController auth = new AuthController(new UserRepository(data),
                new SessionRepository(data, Duration.ofDays(7), Duration.ofHours(24)),
                new PasswordHasher(new byte[32], 2), new PasswordPolicy(password -> false), TestMfa.service(data), false);
        StudyRepository studyRepository = new StudyRepository(data);
        StudyGenerator generator = new StudyGenerator(studyRepository, null, id -> Optional.empty(), Runnable::run);
        StudyController study = new StudyController(generator, studyRepository, auth, new QuizAttemptRepository(data));
        GoalController goal = new GoalController(new GoalRepository(data), auth);
        server = new ApiServer(routes -> {
            auth.register(routes);
            study.register(routes);
            goal.register(routes);
        });
        TestDatabase.addVideo(VIDEO, TestDatabase.topicId("Math"));
        TestDatabase.exec("INSERT INTO video_study (youtube_id, summary, questions, model) VALUES (?, 'Plants make food.', CAST(? AS jsonb), 'test')",
                VIDEO, GoalRepositoryTest.QUIZ);
    }

    @AfterEach
    void stop() {
        server.close();
    }

    private JsonNode goal() {
        HttpResponse<String> response = server.get(PATH);
        assertEquals(200, response.statusCode());
        return server.json(response);
    }

    private HttpResponse<String> put(String json) {
        return server.send("PUT", PATH, json);
    }

    private HttpResponse<String> answer(int question, int choice) {
        return server.send("POST", "/api/videos/" + VIDEO + "/study/answers",
                "{\"question\":" + question + ",\"choice\":" + choice + "}");
    }

    @Test
    void guestsGetNothing() {
        assertEquals(401, server.get(PATH).statusCode());
        assertEquals(401, put("{\"dailyGoal\":10}").statusCode());
    }

    @Test
    void aNewAccountStartsOnRegular() {
        server.send("POST", "/api/auth/register", REGISTER);
        JsonNode body = goal();
        assertEquals(5, body.get("dailyGoal").asInt());
        assertEquals(0, body.get("doneToday").asInt());
        assertFalse(body.get("met").asBoolean());
        assertEquals(0, body.get("streak").asInt());
        assertEquals(0, body.get("freezesHeld").asInt());
        assertEquals(2, body.get("maxFreezes").asInt());
        assertEquals(0, body.get("freezesUsed").size());
        assertEquals(4, body.get("choices").size());
        assertEquals("Casual", body.get("choices").get(0).get("name").asText());
        assertEquals(3, body.get("choices").get(0).get("actions").asInt());
        assertEquals(LocalDate.now(ZoneOffset.UTC).toString(), body.get("today").asText());
    }

    @Test
    void rightFirstAnswersMoveTheCountAndWrongOnesDont() {
        server.send("POST", "/api/auth/register", REGISTER);
        answer(0, 1);
        answer(1, 2);
        // a retake of a question already answered doesn't count again
        answer(0, 1);
        JsonNode body = goal();
        assertEquals(1, body.get("doneToday").asInt());
        assertEquals(1, body.get("streak").asInt());
    }

    @Test
    void theSameAnswerSentManyTimesAtOnceCountsOnce() throws Exception {
        server.send("POST", "/api/auth/register", REGISTER);
        ExecutorService pool = Executors.newFixedThreadPool(20);
        try {
            List<Future<HttpResponse<String>>> sent = new ArrayList<>();
            for (int i = 0; i < 20; i++) {
                sent.add(pool.submit(() -> answer(0, 1)));
                sent.add(pool.submit(() -> server.get(PATH)));
            }
            for (Future<HttpResponse<String>> response : sent) {
                assertEquals(200, response.get().statusCode());
            }
        } finally {
            pool.shutdown();
        }
        assertEquals(1, goal().get("doneToday").asInt());
    }

    @Test
    void pickingAGoalSavesItAndAnswersWithTheNewStatus() {
        server.send("POST", "/api/auth/register", REGISTER);
        answer(0, 1);
        answer(1, 0);
        answer(2, 3);
        for (int value : new int[]{3, 5, 10, 20}) {
            HttpResponse<String> response = put("{\"dailyGoal\":" + value + "}");
            assertEquals(200, response.statusCode());
            JsonNode body = server.json(response);
            assertEquals(value, body.get("dailyGoal").asInt());
            assertEquals(3, body.get("doneToday").asInt());
            assertEquals(value == 3, body.get("met").asBoolean());
            assertEquals(value, goal().get("dailyGoal").asInt());
        }
    }

    @Test
    void onlyTheFourGoalsAreAccepted() {
        server.send("POST", "/api/auth/register", REGISTER);
        put("{\"dailyGoal\":10}");
        for (String body : new String[]{"{}", "{\"dailyGoal\":4}", "{\"dailyGoal\":0}", "{\"dailyGoal\":-3}",
                "{\"dailyGoal\":\"5\"}", "{\"dailyGoal\":5.0}", "{\"dailyGoal\":null}", "{\"dailyGoal\":true}",
                "{\"dailyGoal\":[5]}", "{\"dailyGoal\":99999999999999999999}", "{\"dailyGoal\":5,\"userId\":1}",
                "{\"dailyGoal\":5,\"doneToday\":5}", "not json", "[5]"}) {
            HttpResponse<String> response = put(body);
            assertEquals(400, response.statusCode(), body);
            assertFalse(response.body().contains("Exception"), body);
        }
        assertEquals(10, goal().get("dailyGoal").asInt());
    }

    @Test
    void changesNeedJsonFromOurSite() {
        server.send("POST", "/api/auth/register", REGISTER);
        HttpResponse<String> form = server.send(server.builder(PATH)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .PUT(HttpRequest.BodyPublishers.ofString("dailyGoal=20")));
        assertEquals(415, form.statusCode());
        HttpResponse<String> crossSite = server.send(server.builder(PATH)
                .header("Content-Type", "application/json")
                .header("Origin", "https://outside.example")
                .PUT(HttpRequest.BodyPublishers.ofString("{\"dailyGoal\":20}")));
        assertEquals(403, crossSite.statusCode());
        assertEquals(5, goal().get("dailyGoal").asInt());
    }

    @Test
    void eachUserOnlySeesAndChangesTheirOwn() {
        server.send("POST", "/api/auth/register", REGISTER);
        answer(0, 1);
        put("{\"dailyGoal\":20}");
        server.clearCookies();

        server.send("POST", "/api/auth/register", REGISTER_OTHER);
        JsonNode other = goal();
        assertEquals(5, other.get("dailyGoal").asInt());
        assertEquals(0, other.get("doneToday").asInt());
        put("{\"dailyGoal\":3}");

        assertEquals(20, TestDatabase.number("SELECT daily_goal FROM users WHERE username = 'testuser'"));
        assertEquals(3, TestDatabase.number("SELECT daily_goal FROM users WHERE username = 'otheruser'"));
    }

    @Test
    void changingTheGoalTooFastIsLimited() {
        server.send("POST", "/api/auth/register", REGISTER);
        for (int i = 0; i < FeedController.WRITES_PER_USER_PER_MINUTE; i++) {
            assertEquals(200, put("{\"dailyGoal\":" + (i % 2 == 0 ? 10 : 5) + "}").statusCode());
        }
        assertEquals(429, put("{\"dailyGoal\":20}").statusCode());
        // reading isn't a change, so it still works
        assertEquals(200, server.get(PATH).statusCode());
        assertTrue(goal().get("dailyGoal").asInt() != 20);
    }

    @Test
    void parallelReadsSpendAFreezeOnce() throws Exception {
        server.send("POST", "/api/auth/register", REGISTER);
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        TestDatabase.exec("INSERT INTO quiz_streaks (user_id, current_days, last_day, freezes_held) "
                + "SELECT id, 9, ?, 2 FROM users WHERE username = 'testuser'", today.minusDays(2));
        ExecutorService pool = Executors.newFixedThreadPool(20);
        try {
            List<Future<HttpResponse<String>>> sent = new ArrayList<>();
            for (int i = 0; i < 20; i++) {
                sent.add(pool.submit(() -> server.get(PATH)));
            }
            for (Future<HttpResponse<String>> response : sent) {
                JsonNode body = server.json(response.get());
                assertEquals(9, body.get("streak").asInt());
                assertEquals(1, body.get("freezesHeld").asInt());
                assertEquals(today.minusDays(1).toString(), body.get("freezesUsed").get(0).asText());
            }
        } finally {
            pool.shutdown();
        }
        assertEquals(1, TestDatabase.number("SELECT count(*) FROM streak_freezes_used"));
    }
}
