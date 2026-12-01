package edu.cpsc488.brainfeed.study;

import edu.cpsc488.brainfeed.ApiServer;
import edu.cpsc488.brainfeed.auth.AuthController;
import edu.cpsc488.brainfeed.auth.PasswordHasher;
import edu.cpsc488.brainfeed.auth.PasswordPolicy;
import edu.cpsc488.brainfeed.auth.SessionRepository;
import edu.cpsc488.brainfeed.auth.TestMfa;
import edu.cpsc488.brainfeed.auth.UserRepository;
import edu.cpsc488.brainfeed.db.TestDatabase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.http.HttpResponse;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

// Reporting a wrong summary or quiz over real HTTP, wired like App.java against a real database.
class QuizReportApiTest {

    static final String VIDEO = "video000001";
    static final String REGISTER = "{\"email\":\"test@sru.edu\",\"username\":\"testuser\",\"password\":\"quiet lemon river walk\"}";
    static final String WRONG_ANSWER = "{\"reason\":\"wrong_answer\"}";

    ApiServer server;

    static void addQuiz(String youtubeId) {
        TestDatabase.exec("""
                INSERT INTO video_study (youtube_id, summary, questions, model) VALUES (?, 'Plants make food.', CAST(? AS jsonb), 'test')
                """, youtubeId, """
                [{"question":"What do plants use?","options":["Sand","Sunlight","Salt","Rocks"],"answerIndex":1,"explanation":"Photosynthesis uses sunlight."}]
                """);
    }

    @BeforeEach
    void setUp() {
        TestDatabase.reset();
        var data = TestDatabase.get();
        AuthController auth = new AuthController(new UserRepository(data),
                new SessionRepository(data, Duration.ofDays(7), Duration.ofHours(24)),
                new PasswordHasher(new byte[32], 2), new PasswordPolicy(password -> false), TestMfa.service(data), false);
        QuizReportController reports = new QuizReportController(new QuizReportRepository(data), auth);
        server = new ApiServer(routes -> {
            auth.register(routes);
            reports.register(routes);
        });
        TestDatabase.addVideo(VIDEO, TestDatabase.topicId("Math"));
        addQuiz(VIDEO);
    }

    @AfterEach
    void stop() {
        server.close();
    }

    private HttpResponse<String> report(String youtubeId, String json) {
        return server.send("PUT", "/api/me/quiz-reports/" + youtubeId, json);
    }

    private long userId() {
        return TestDatabase.number("SELECT id FROM users WHERE username = 'testuser'");
    }

    @Test
    void guestsCantReport() {
        assertEquals(401, report(VIDEO, WRONG_ANSWER).statusCode());
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM quiz_reports"));
    }

    @Test
    void reportingAgainReplacesTheFirstReport() {
        server.send("POST", "/api/auth/register", REGISTER);
        HttpResponse<String> first = report(VIDEO, "{\"reason\":\"wrong_answer\",\"details\":\"Plants use sunlight, not sand\"}");
        assertEquals(200, first.statusCode());
        assertFalse(server.json(first).get("updated").asBoolean());
        assertEquals("Plants use sunlight, not sand", TestDatabase.text("SELECT details FROM quiz_reports"));

        HttpResponse<String> second = report(VIDEO, "{\"reason\":\"confusing\",\"details\":null}");
        assertEquals(200, second.statusCode());
        assertTrue(server.json(second).get("updated").asBoolean());
        assertEquals(1, TestDatabase.number("SELECT count(*) FROM quiz_reports WHERE user_id = ?", userId()));
        assertEquals("confusing", TestDatabase.text("SELECT reason FROM quiz_reports"));
        assertNull(TestDatabase.text("SELECT details FROM quiz_reports"));
    }

    @Test
    void detailsAreCleanedToOneLine() {
        server.send("POST", "/api/auth/register", REGISTER);
        // a line break, a zero-width space and a tab; full-width letters become plain ones
        assertEquals(200, report(VIDEO, "{\"reason\":\"other\",\"details\":\"  Line one\\nli\\u200Bne two\\t\\uFF2F\\uFF2B  \"}").statusCode());
        assertEquals("Line one line two OK",TestDatabase.text("SELECT details FROM quiz_reports"));
        // only spaces counts as no details
        assertEquals(200, report(VIDEO, "{\"reason\":\"other\",\"details\":\"   \"}").statusCode());
        assertNull(TestDatabase.text("SELECT details FROM quiz_reports"));
    }

    @Test
    void badReportsAreRefused() {
        server.send("POST", "/api/auth/register", REGISTER);
        assertEquals(400, report(VIDEO, "{\"reason\":\"spam\"}").statusCode());
        assertEquals(400, report(VIDEO, "{}").statusCode());
        assertEquals(400, report(VIDEO, "{\"reason\":\"other\",\"details\":\"" + "x".repeat(201) + "\"}").statusCode());
        // strict JSON: no extra fields, such as trying to report as someone else
        assertEquals(400, report(VIDEO, "{\"reason\":\"other\",\"userId\":1}").statusCode());
        assertEquals(400, report("bad.id", WRONG_ANSWER).statusCode());
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM quiz_reports"));
        // exactly 200 is fine
        assertEquals(200, report(VIDEO, "{\"reason\":\"other\",\"details\":\"" + "x".repeat(200) + "\"}").statusCode());
    }

    @Test
    void aVideoWithNoQuizCantBeReported() {
        server.send("POST", "/api/auth/register", REGISTER);
        TestDatabase.addVideo("video000002", TestDatabase.topicId("Math"));
        assertEquals(404, report("video000002", WRONG_ANSWER).statusCode());
        assertEquals(404, report("video000099", WRONG_ANSWER).statusCode());
    }

    @Test
    void reportsAreRateLimitedPerAccount() {
        server.send("POST", "/api/auth/register", REGISTER);
        for (int i = 0; i < QuizReportController.PER_USER_PER_HOUR; i++) {
            assertEquals(200, report(VIDEO, WRONG_ANSWER).statusCode());
        }
        assertEquals(429, report(VIDEO, WRONG_ANSWER).statusCode());
    }

    @Test
    void reportsAreRateLimitedPerIpAcrossAccounts() {
        int sent = 0;
        int account = 0;
        // fresh accounts from one IP, each staying under its own limit
        while (sent < QuizReportController.PER_IP_PER_HOUR) {
            server.clearCookies();
            TestDatabase.exec("DELETE FROM users");
            server.send("POST", "/api/auth/register", REGISTER.replace("testuser", "testuser" + account++));
            for (int i = 0; i < 10 && sent < QuizReportController.PER_IP_PER_HOUR; i++, sent++) {
                assertEquals(200, report(VIDEO, WRONG_ANSWER).statusCode());
            }
        }
        assertEquals(429, report(VIDEO, WRONG_ANSWER).statusCode());
    }

    @Test
    void deletingTheAccountDeletesItsReports() {
        server.send("POST", "/api/auth/register", REGISTER);
        report(VIDEO, WRONG_ANSWER);
        assertEquals(204, server.send("DELETE", "/api/me/account", "{\"password\":\"quiet lemon river walk\"}").statusCode());
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM quiz_reports"));
    }
}
