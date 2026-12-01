package edu.cpsc488.brainfeed.admin;

import com.fasterxml.jackson.databind.JsonNode;
import edu.cpsc488.brainfeed.ApiServer;
import edu.cpsc488.brainfeed.auth.AuthController;
import edu.cpsc488.brainfeed.auth.PasswordHasher;
import edu.cpsc488.brainfeed.auth.PasswordPolicy;
import edu.cpsc488.brainfeed.auth.SessionRepository;
import edu.cpsc488.brainfeed.auth.TestMfa;
import edu.cpsc488.brainfeed.auth.UserRepository;
import edu.cpsc488.brainfeed.db.TestDatabase;
import edu.cpsc488.brainfeed.reading.ReadingController;
import edu.cpsc488.brainfeed.reading.ReadingRepository;
import edu.cpsc488.brainfeed.study.QuizReportController;
import edu.cpsc488.brainfeed.study.QuizReportRepository;
import edu.cpsc488.brainfeed.study.StudyController;
import edu.cpsc488.brainfeed.study.StudyGenerator;
import edu.cpsc488.brainfeed.study.StudyRepository;
import edu.cpsc488.brainfeed.progress.QuizAttemptRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

// The admin page's reported quizzes and Quick reads over real HTTP, wired like App.java. Who can
// reach these routes at all is in AccessControlTest.
class ModerationApiTest {

    static final String VIDEO = "video000001";
    static final String ADMIN = "{\"email\":\"admin@sru.edu\",\"username\":\"testadmin\",\"password\":\"quiet lemon river walk\"}";
    static final String USER = "{\"email\":\"test@sru.edu\",\"username\":\"testuser\",\"password\":\"quiet lemon river walk\"}";
    static final String REASON = "{\"reason\":\"Answer key is wrong\"}";

    ApiServer server;
    int math;

    @BeforeEach
    void setUp() {
        TestDatabase.reset();
        var data = TestDatabase.get();
        AuthController auth = new AuthController(new UserRepository(data),
                new SessionRepository(data, Duration.ofDays(7), Duration.ofHours(24)),
                new PasswordHasher(new byte[32], 2), new PasswordPolicy(password -> false), TestMfa.service(data), false);
        StudyRepository studyRepository = new StudyRepository(data);
        // no LLM: a rewritten quiz just waits to be written
        StudyGenerator generator = new StudyGenerator(studyRepository, null, id -> Optional.empty(), Runnable::run);
        server = new ApiServer(routes -> {
            auth.register(routes);
            new StudyController(generator, studyRepository, auth, new QuizAttemptRepository(data)).register(routes);
            new QuizReportController(new QuizReportRepository(data), auth).register(routes);
            new AdminController(new AdminRepository(data), auth).register(routes);
            new ReadingController(new ReadingRepository(data)).register(routes);
        });
        math = TestDatabase.topicId("Math");
        TestDatabase.addVideo(VIDEO, math);
        ModerationRepositoryTest.addQuiz(VIDEO);

        // a user reports the quiz, then an admin signs in
        server.send("POST", "/api/auth/register", USER);
        server.send("PUT", "/api/me/quiz-reports/" + VIDEO, "{\"reason\":\"wrong_answer\",\"details\":\"It's sunlight\"}");
        server.clearCookies();
        server.send("POST", "/api/auth/register", ADMIN);
        TestDatabase.makeAdmin(TestDatabase.number("SELECT id FROM users WHERE username = 'testadmin'"));
    }

    @AfterEach
    void stop() {
        server.close();
    }

    @Test
    void adminsSeeReportedQuizzesWithTheAnswerKey() {
        HttpResponse<String> response = server.get("/api/admin/quiz-reports");
        assertEquals(200, response.statusCode());
        JsonNode quiz = server.json(response).get("quizzes").get(0);
        assertEquals(VIDEO, quiz.get("youtubeId").asText());
        assertEquals(1, quiz.get("reports").asInt());
        assertEquals(1, quiz.get("reasons").get("wrongAnswer").asInt());
        assertEquals("It's sunlight", quiz.get("details").get(0).asText());
        assertEquals("Plants make food.", quiz.get("summary").asText());
        assertEquals(1, quiz.get("questions").get(0).get("answerIndex").asInt());
        // reporters aren't named
        assertFalse(response.body().contains("testuser"));
    }

    @Test
    void rewritingTakesTheQuizAwayUntilItsWrittenAgain() {
        assertEquals(400, server.send("POST", "/api/admin/quiz-reports/" + VIDEO + "/rewrite", "{\"reason\":\"\"}").statusCode());
        assertEquals(400, server.send("POST", "/api/admin/quiz-reports/bad/rewrite", REASON).statusCode());
        assertEquals(204, server.send("POST", "/api/admin/quiz-reports/" + VIDEO + "/rewrite", REASON).statusCode());

        assertEquals(0, server.json(server.get("/api/admin/quiz-reports")).get("quizzes").size());
        // next time it's opened it's written again (here the writer is off, so it says so)
        assertEquals("unavailable", server.json(server.get("/api/videos/" + VIDEO + "/study")).get("status").asText());
        assertEquals(404, server.send("POST", "/api/admin/quiz-reports/" + VIDEO + "/rewrite", REASON).statusCode());
        assertEquals("rewrite_quiz", server.json(server.get("/api/admin/actions")).get("actions").get(0).get("action").asText());
    }

    @Test
    void dismissingClearsTheReports() {
        assertEquals(400, server.send("DELETE", "/api/admin/quiz-reports/" + VIDEO, null).statusCode());
        assertEquals(204, server.send("DELETE", "/api/admin/quiz-reports/" + VIDEO, "{\"reason\":\"Checked, it's right\"}").statusCode());
        assertEquals(0, server.json(server.get("/api/admin/quiz-reports")).get("quizzes").size());
        assertEquals("ready", server.json(server.get("/api/videos/" + VIDEO + "/study")).get("status").asText());
        assertEquals(404, server.send("DELETE", "/api/admin/quiz-reports/" + VIDEO, REASON).statusCode());
        JsonNode action = server.json(server.get("/api/admin/actions")).get("actions").get(0);
        assertEquals("dismiss_quiz_reports", action.get("action").asText());
        assertEquals("Checked, it's right", action.get("reason").asText());
    }

    @Test
    void hidingAQuickReadTakesItOutOfTheFeedUntilUnhidden() {
        TestDatabase.exec("INSERT INTO topic_readings (topic_id, page_id, title, extract) VALUES (?, 1, 'Mathematics', 'Math is the study of numbers.')", math);
        String feed = "/api/readings?topics=" + math;
        assertEquals(1, server.json(server.get(feed)).get("readings").size());

        HttpResponse<String> list = server.get("/api/admin/readings?q=Math");
        assertEquals(200, list.statusCode());
        JsonNode row = server.json(list).get("readings").get(0);
        assertEquals("Mathematics", row.get("title").asText());
        assertFalse(row.get("hidden").asBoolean());

        assertEquals(400, server.send("PUT", "/api/admin/readings/" + math + "/hidden", "{\"reason\":\" \"}").statusCode());
        assertEquals(400, server.send("PUT", "/api/admin/readings/abc/hidden", REASON).statusCode());
        assertEquals(404, server.send("PUT", "/api/admin/readings/999999/hidden", REASON).statusCode());
        assertEquals(204, server.send("PUT", "/api/admin/readings/" + math + "/hidden", "{\"reason\":\"Vandalized\"}").statusCode());
        assertEquals(0, server.json(server.get(feed)).get("readings").size());
        assertTrue(server.json(server.get("/api/admin/readings?q=Math")).get("readings").get(0).get("hidden").asBoolean());

        assertEquals(204, server.send("DELETE", "/api/admin/readings/" + math + "/hidden", null).statusCode());
        assertEquals(1, server.json(server.get(feed)).get("readings").size());
        assertEquals(404, server.send("DELETE", "/api/admin/readings/" + math + "/hidden", null).statusCode());
    }

    @Test
    void refreshingOnlyMarksTheReadingDue() {
        assertEquals(404, server.send("POST", "/api/admin/readings/" + math + "/refresh", null).statusCode());
        TestDatabase.exec("INSERT INTO topic_readings (topic_id, page_id, title, extract) VALUES (?, 1, 'Mathematics', 'Math is the study of numbers.')", math);
        assertEquals(204, server.send("POST", "/api/admin/readings/" + math + "/refresh", null).statusCode());
        assertEquals(1, TestDatabase.number("SELECT count(*) FROM topic_readings WHERE refresh_requested"));
        // still shown until the refresher replaces it
        assertEquals(1, server.json(server.get("/api/readings?topics=" + math)).get("readings").size());
        assertEquals("refresh_reading", server.json(server.get("/api/admin/actions")).get("actions").get(0).get("action").asText());
    }
}
