package edu.cpsc488.brainfeed.quickcheck;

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
import edu.cpsc488.brainfeed.goal.GoalController;
import edu.cpsc488.brainfeed.goal.GoalRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

// The Quick check routes over real HTTP, wired like App.java against a real database. The
// questions are saved straight through the repository, as QuickCheckWriter would.
class QuickCheckApiTest {

    static final String REGISTER = "{\"email\":\"test@sru.edu\",\"username\":\"testuser\",\"password\":\"quiet lemon river walk\"}";

    @TempDir
    Path folder;

    ApiServer server;
    QuickCheckRepository repository;
    int space;
    long reading;
    String list;

    @BeforeEach
    void setUp() {
        TestDatabase.reset();
        var data = TestDatabase.get();
        AuthController auth = new AuthController(new UserRepository(data),
                new SessionRepository(data, Duration.ofDays(7), Duration.ofHours(24)),
                new PasswordHasher(new byte[32], 2), new PasswordPolicy(password -> false), TestMfa.service(data), false);
        repository = new QuickCheckRepository(data);
        AdminController admin = new AdminController(new AdminRepository(data), auth);
        server = new ApiServer(routes -> {
            auth.register(routes);
            admin.register(routes);
            new GoalController(new GoalRepository(data), auth).register(routes);
            new QuickCheckController(repository, auth).register(routes);
            new QuickCheckAdminController(repository, admin).register(routes);
        });
        space = TestDatabase.topicId("Space");
        reading = QuickCheckRepositoryTest.addReading(space, "wikibooks");
        repository.save(reading, "Outer space", QuickCheckRepositoryTest.questions(3), "m");
        list = "/api/quick-checks?topics=" + space + "&seed=1";
    }

    @AfterEach
    void stop() {
        server.close();
    }

    private JsonNode checks() {
        HttpResponse<String> response = server.get(list);
        assertEquals(200, response.statusCode(), response.body());
        return server.json(response);
    }

    private HttpResponse<String> answer(long checkId, String body) {
        return server.send("POST", "/api/quick-checks/" + checkId + "/answer", body);
    }

    /** The saved answer of a question, read straight from the database. */
    private int answerOf(long checkId) {
        return (int) TestDatabase.number("SELECT answer_index FROM quick_checks WHERE id = ?", checkId);
    }

    @Test
    void guestsGetAQuestionWithItsSourceButNeverTheAnswer() {
        JsonNode body = checks();
        assertFalse(body.get("signedIn").asBoolean());
        assertEquals(1, body.get("checks").size());
        JsonNode check = body.get("checks").get(0);
        assertEquals(4, check.get("options").size());
        assertEquals("Space", check.get("topicName").asText());
        assertEquals("Wikibooks", check.get("sourceName").asText());
        assertEquals("Outer space", check.get("title").asText());
        assertTrue(check.get("url").asText().startsWith("https://en.wikibooks.org/"));
        assertTrue(check.get("licenseUrl").asText().startsWith("https://creativecommons.org/"));
        // no answer, no explanation, nothing about anyone
        for (String hidden : List.of("answerIndex", "answer_index", "answer", "explanation", "correct", "userId")) {
            assertFalse(check.has(hidden), hidden);
        }
        assertFalse(server.get(list).body().contains("Because "));
    }

    @Test
    void anAnswerIsCheckedOnTheServerAndOnlyThenRevealed() {
        long id = checks().get("checks").get(0).get("id").asLong();
        int right = answerOf(id);
        HttpResponse<String> wrong = answer(id, "{\"choice\":" + ((right + 1) % 4) + "}");
        assertEquals(200, wrong.statusCode(), wrong.body());
        JsonNode result = server.json(wrong);
        assertFalse(result.get("correct").asBoolean());
        assertEquals(right, result.get("answerIndex").asInt());
        assertTrue(result.get("explanation").asText().startsWith("Because "));
        assertFalse(result.get("signedIn").asBoolean());
        assertFalse(result.get("countsTowardGoal").asBoolean());

        JsonNode correct = server.json(answer(id, "{\"choice\":" + right + "}"));
        assertTrue(correct.get("correct").asBoolean());
        // guests' answers aren't saved
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM quick_check_answers"));
        assertEquals(1, checks().get("checks").size());
    }

    @Test
    void signedInAnswersAreRememberedAndARightFirstOneCountsOnceTowardTheGoal() {
        server.send("POST", "/api/auth/register", REGISTER);
        assertTrue(checks().get("signedIn").asBoolean());
        long id = checks().get("checks").get(0).get("id").asLong();
        int right = answerOf(id);

        JsonNode first = server.json(answer(id, "{\"choice\":" + right + "}"));
        assertTrue(first.get("correct").asBoolean());
        assertTrue(first.get("countsTowardGoal").asBoolean());
        JsonNode again = server.json(answer(id, "{\"choice\":" + right + "}"));
        assertTrue(again.get("correct").asBoolean());
        assertFalse(again.get("countsTowardGoal").asBoolean());
        assertEquals(1, server.json(server.get("/api/me/goal")).get("doneToday").asInt());

        // that question doesn't come back to them, but the reading's next one does
        JsonNode next = checks().get("checks");
        assertEquals(1, next.size());
        assertTrue(next.get(0).get("id").asLong() != id);
        // and no points, streak or leaderboard place came from it
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM quiz_attempts"));
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM quiz_streaks"));
    }

    @Test
    void badInputIsA400AndNothingIsSaved() {
        server.send("POST", "/api/auth/register", REGISTER);
        long id = checks().get("checks").get(0).get("id").asLong();
        for (String body : List.of("{}", "{\"choice\":\"1\"}", "{\"choice\":1.5}", "{\"choice\":null}", "{\"choice\":4}",
                "{\"choice\":-1}", "{\"choice\":true}", "{\"choice\":1,\"correct\":true}", "{\"choice\":1,\"userId\":2}",
                "not json")) {
            assertEquals(400, answer(id, body).statusCode(), body);
        }
        for (String bad : List.of("abc", "0", "-1", "1.5")) {
            assertEquals(400, server.send("POST", "/api/quick-checks/" + bad + "/answer", "{\"choice\":0}").statusCode(), bad);
        }
        for (String query : List.of("", "?topics=", "?topics=abc", "?topics=1&seed=x", "?topics=1&limit=0",
                "?topics=1&limit=21", "?topics=1&limit=1.5")) {
            assertEquals(400, server.get("/api/quick-checks" + query).statusCode(), query);
        }
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM quick_check_answers"));
    }

    @Test
    void aMissingOrHiddenQuestionIsA404WithoutItsAnswer() {
        long id = checks().get("checks").get(0).get("id").asLong();
        assertEquals(404, answer(999_999_999L, "{\"choice\":0}").statusCode());
        TestDatabase.exec("UPDATE topic_readings SET hidden = true WHERE id = ?", reading);
        HttpResponse<String> hidden = answer(id, "{\"choice\":0}");
        assertEquals(404, hidden.statusCode());
        assertFalse(hidden.body().contains("answerIndex"));
        assertEquals(0, checks().get("checks").size());
    }

    @Test
    void answersNeedJsonFromOurSite() {
        long id = checks().get("checks").get(0).get("id").asLong();
        String path = "/api/quick-checks/" + id + "/answer";
        HttpResponse<String> form = server.send(server.builder(path)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString("choice=1")));
        assertEquals(415, form.statusCode());
        HttpResponse<String> crossSite = server.send(server.builder(path)
                .header("Content-Type", "application/json")
                .header("Origin", "https://evil.example")
                .POST(HttpRequest.BodyPublishers.ofString("{\"choice\":1}")));
        assertEquals(403, crossSite.statusCode());
    }

    @Test
    void tooManyAnswersGetA429AndALogLine() {
        SecurityLogFile file = new SecurityLogFile(folder.resolve("security.log"), 1_000_000);
        // SecurityLog is static, like in App; undone below so other tests don't write here
        SecurityLog.writeTo(file);
        try {
            long id = checks().get("checks").get(0).get("id").asLong();
            server.send("POST", "/api/auth/register", REGISTER);
            // bad requests count too, since the limit is checked before the input
            for (int i = 0; i < QuickCheckController.ANSWERS_PER_USER_PER_MINUTE; i++) {
                answer(id, "{}");
            }
            assertEquals(429, answer(id, "{\"choice\":0}").statusCode());
            assertEquals(0, TestDatabase.number("SELECT count(*) FROM quick_check_answers"));
            assertTrue(file.readRecent(20).stream()
                    .anyMatch(e -> e.event().equals("quick_check_answers_rate_limited") && e.outcome().equals("failure")));
        } finally {
            SecurityLog.writeTo(null);
        }
    }

    @Test
    void guestsAnswersAreLimitedPerIp() {
        int sent = QuickCheckController.ANSWERS_PER_IP_PER_MINUTE + 5;
        int limited = 0;
        for (int i = 0; i < sent; i++) {
            if (answer(1, "not json").statusCode() == 429) {
                limited++;
            }
        }
        assertEquals(5, limited);
    }

    @Test
    void tooManyReadsGetA429() {
        int[] byStatus = new int[600];
        int sent = FeedController.READS_PER_IP_PER_MINUTE + 5;
        // junk counts too, since the limit is checked before the query is read
        for (int i = 0; i < sent; i++) {
            byStatus[server.get("/api/quick-checks?topics=abc").statusCode()]++;
        }
        ApiServer.assertGetBurstLimited(byStatus, 400, FeedController.READS_PER_IP_PER_MINUTE, sent, "quick checks");
    }

    @Test
    void adminsCanSeeAndRewriteASet() {
        server.send("POST", "/api/auth/register", REGISTER);
        long admin = TestDatabase.number("SELECT id FROM users WHERE username = 'testuser'");
        TestDatabase.makeAdmin(admin);

        HttpResponse<String> listed = server.get("/api/admin/quick-checks?q=outer");
        assertEquals(200, listed.statusCode(), listed.body());
        JsonNode first = server.json(listed).get("sets").get(0);
        assertEquals(3, first.get("questions").size());
        assertEquals(reading, first.get("readingId").asLong());
        assertTrue(first.get("questions").get(0).has("answerIndex"));
        long setId = first.get("id").asLong();

        String rewrite = "/api/admin/quick-checks/" + setId + "/rewrite";
        assertEquals(400, server.send("POST", rewrite, "{\"reason\":\" \"}").statusCode());
        assertEquals(400, server.send("POST", rewrite, "{\"reason\":\"x\",\"extra\":1}").statusCode());
        assertEquals(400, server.send("POST", "/api/admin/quick-checks/abc/rewrite", "{\"reason\":\"x\"}").statusCode());
        assertEquals(204, server.send("POST", rewrite, "{\"reason\":\"Wrong answer key\"}").statusCode());
        assertEquals(404, server.send("POST", rewrite, "{\"reason\":\"Wrong answer key\"}").statusCode());
        assertEquals(0, checks().get("checks").size());
        assertEquals(1, TestDatabase.number("SELECT count(*) FROM admin_actions WHERE action = 'rewrite_quick_checks'"));
    }

    @Test
    void nonAdminsCantUseTheAdminRoutes() {
        assertEquals(401, server.get("/api/admin/quick-checks").statusCode());
        server.send("POST", "/api/auth/register", REGISTER);
        assertEquals(403, server.get("/api/admin/quick-checks").statusCode());
        assertEquals(403, server.send("POST", "/api/admin/quick-checks/1/rewrite", "{\"reason\":\"x\"}").statusCode());
    }
}
