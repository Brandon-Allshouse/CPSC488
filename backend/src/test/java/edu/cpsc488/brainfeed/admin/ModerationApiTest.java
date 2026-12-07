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
import edu.cpsc488.brainfeed.reading.Source;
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
import java.util.ArrayList;
import java.util.List;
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
        // saved without a type, so it's shown as multiple choice
        assertEquals("multiple_choice", quiz.get("questions").get(0).get("type").asText());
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

    // The admin page's list filters run on the server, so they reach past the first 50 rows.
    @Test
    void userListFiltersByStatus() {
        server.send("PUT", "/api/admin/users/" + TestDatabase.number("SELECT id FROM users WHERE username = 'testuser'") + "/ban",
                "{\"reason\":\"Spam\"}");
        assertEquals(List.of("testadmin", "testuser"), names(server.get("/api/admin/users"), "users", "username"));
        assertEquals(List.of("testadmin", "testuser"), names(server.get("/api/admin/users?status="), "users", "username"));
        assertEquals(List.of("testadmin", "testuser"), names(server.get("/api/admin/users?status=all"), "users", "username"));
        assertEquals(List.of(), names(server.get("/api/admin/users?status=active"), "users", "username"));
        assertEquals(List.of("testuser"), names(server.get("/api/admin/users?status=banned"), "users", "username"));
        assertEquals(List.of("testadmin"), names(server.get("/api/admin/users?status=admin"), "users", "username"));
        assertEquals(List.of("testuser"), names(server.get("/api/admin/users?q=test%40sru&status=banned"), "users", "username"));
        assertEquals(List.of(), names(server.get("/api/admin/users?q=admin%40sru&status=banned"), "users", "username"));
        for (String bad : new String[]{"banned%27--", "BANNED", "deleted", "shown"}) {
            assertError(server.get("/api/admin/users?status=" + bad), AdminController.BAD_USER_STATUS);
        }
    }

    @Test
    void videoListFiltersByTopicAndSubject() {
        int algebra = TestDatabase.topicId("Algebra 2");
        int space = TestDatabase.topicId("Space");
        TestDatabase.addVideo("video000002", algebra);
        TestDatabase.addVideo("video000003", space);
        assertEquals(3, server.json(server.get("/api/admin/videos")).get("videos").size());
        // a subject brings its sub-topics along
        assertEquals(List.of(VIDEO, "video000002"), sorted(names(server.get("/api/admin/videos?topic=" + math), "videos", "youtubeId")));
        assertEquals(List.of("video000002"), names(server.get("/api/admin/videos?topic=" + algebra), "videos", "youtubeId"));
        assertEquals(List.of("video000002"), names(server.get("/api/admin/videos?q=video000002&topic=" + math), "videos", "youtubeId"));
        assertEquals(List.of(), names(server.get("/api/admin/videos?q=video000003&topic=" + math), "videos", "youtubeId"));
        assertEquals(List.of(), names(server.get("/api/admin/videos?topic=999999"), "videos", "youtubeId"));
        assertError(server.get("/api/admin/videos?topic=math"), AdminController.BAD_TOPIC);
    }

    @Test
    void quickReadListFiltersByStatus() {
        int algebra = TestDatabase.topicId("Algebra 2");
        TestDatabase.exec("INSERT INTO topic_readings (topic_id, page_id, title, extract) VALUES (?, 1, 'Mathematics', 'Math is the study of numbers.')", math);
        TestDatabase.exec("INSERT INTO topic_readings (topic_id, page_id, title, extract) VALUES (?, 2, 'Algebra', 'Algebra uses letters.')", algebra);
        assertEquals(204, server.send("POST", "/api/admin/readings/" + algebra + "/refresh", null).statusCode());
        assertEquals(204, server.send("PUT", "/api/admin/readings/" + TestDatabase.topicId("Space") + "/hidden", "{\"reason\":\"Wrong article\"}").statusCode());

        // Space is hidden as a whole, so it's listed once per source; these check the Wikipedia rows
        assertEquals(List.of("Space", "Algebra 2", "Math"), names(server.get("/api/admin/readings?source=wikipedia"), "readings", "topic"));
        assertEquals(List.of("Space", "Algebra 2", "Math"), names(server.get("/api/admin/readings?source=wikipedia&status=all"), "readings", "topic"));
        assertEquals(List.of("Algebra 2", "Math"), names(server.get("/api/admin/readings?source=wikipedia&status=shown"), "readings", "topic"));
        assertEquals(List.of("Space"), names(server.get("/api/admin/readings?source=wikipedia&status=hidden"), "readings", "topic"));
        assertEquals(List.of("Algebra 2"), names(server.get("/api/admin/readings?source=wikipedia&status=refresh"), "readings", "topic"));
        // never looked up, so only the missing filter lists it
        assertEquals(List.of("Trigonometry"), names(server.get("/api/admin/readings?source=wikipedia&q=Trigonometry&status=missing"), "readings", "topic"));
        assertEquals(List.of("Math"), names(server.get("/api/admin/readings?source=wikipedia&q=Math&status=shown"), "readings", "topic"));
        for (String bad : new String[]{"visible", "HIDDEN", "active"}) {
            assertError(server.get("/api/admin/readings?status=" + bad), AdminController.BAD_READING_STATUS);
        }
        assertEquals(Source.values().length, names(server.get("/api/admin/readings?q=Space"), "readings", "source").size());
        assertEquals(List.of("arxiv"), names(server.get("/api/admin/readings?q=Space&source=arxiv"), "readings", "source"));
        for (String bad : new String[]{"WIKIPEDIA", "example.com", "wikipedia%27--"}) {
            assertError(server.get("/api/admin/readings?source=" + bad), AdminController.BAD_READING_SOURCE);
        }
    }

    @Test
    void oneSourcesQuickReadCanBeHiddenAndRefreshedOnItsOwn() {
        TestDatabase.exec("INSERT INTO topic_readings (topic_id, page_id, title, extract) VALUES (?, 1, 'Mathematics', 'Math is the study of numbers.')", math);
        TestDatabase.exec("INSERT INTO topic_readings (topic_id, source, page_id, title, extract) VALUES (?, 'wikibooks', 575, 'Calculus', 'Calculus is the study of change.')", math);
        String feed = "/api/readings?topics=" + math;
        assertEquals(2, server.json(server.get(feed)).get("readings").size());

        assertEquals(404, server.send("PUT", "/api/admin/readings/" + math + "/hidden?source=arxiv", REASON).statusCode());
        assertEquals(400, server.send("PUT", "/api/admin/readings/" + math + "/hidden?source=evil", REASON).statusCode());
        assertEquals(204, server.send("PUT", "/api/admin/readings/" + math + "/hidden?source=wikibooks", REASON).statusCode());
        JsonNode left = server.json(server.get(feed)).get("readings");
        assertEquals(1, left.size());
        assertEquals("wikipedia", left.get(0).get("source").asText());
        assertEquals(List.of("wikibooks"), names(server.get("/api/admin/readings?q=Math&status=hidden"), "readings", "source"));

        assertEquals(204, server.send("POST", "/api/admin/readings/" + math + "/refresh?source=wikibooks", null).statusCode());
        assertEquals(1, TestDatabase.number("SELECT count(*) FROM topic_readings WHERE refresh_requested AND source = 'wikibooks'"));
        assertEquals(204, server.send("DELETE", "/api/admin/readings/" + math + "/hidden?source=wikibooks", null).statusCode());
        assertEquals(2, server.json(server.get(feed)).get("readings").size());
        assertEquals("Math (#" + math + ") - Wikibooks", server.json(server.get("/api/admin/actions")).get("actions").get(0).get("target").asText());
    }

    @Test
    void actionLogFiltersByActionAndSearch() {
        assertEquals(204, server.send("DELETE", "/api/admin/quiz-reports/" + VIDEO, "{\"reason\":\"Checked, it's right\"}").statusCode());
        assertEquals(204, server.send("PUT", "/api/admin/banned-videos/video000009", "{\"reason\":\"Spam channel\"}").statusCode());

        assertEquals(List.of("video000009", VIDEO), names(server.get("/api/admin/actions"), "actions", "target"));
        assertEquals(List.of("video000009", VIDEO), names(server.get("/api/admin/actions?action=all"), "actions", "target"));
        assertEquals(List.of("video000009"), names(server.get("/api/admin/actions?action=ban_video"), "actions", "target"));
        assertEquals(List.of(VIDEO), names(server.get("/api/admin/actions?q=checked"), "actions", "target"));
        assertEquals(2, names(server.get("/api/admin/actions?q=TESTADMIN"), "actions", "target").size());
        assertEquals(List.of("video000009"), names(server.get("/api/admin/actions?action=ban_video&q=spam"), "actions", "target"));
        assertEquals(List.of(), names(server.get("/api/admin/actions?action=ban_video&q=checked"), "actions", "target"));
        for (String bad : new String[]{"BAN_VIDEO", "delete_user", "ban_video%27%20OR%20%271%27%3D%271"}) {
            assertError(server.get("/api/admin/actions?action=" + bad), AdminController.BAD_ACTION);
        }
        // the search keeps its usual length cap
        assertEquals(400, server.get("/api/admin/actions?q=" + "a".repeat(101)).statusCode());
    }

    private List<String> names(HttpResponse<String> response, String list, String field) {
        assertEquals(200, response.statusCode(), response.body());
        List<String> out = new ArrayList<>();
        server.json(response).get(list).forEach(row -> out.add(row.get(field).asText()));
        return out;
    }

    private static List<String> sorted(List<String> values) {
        return values.stream().sorted().toList();
    }

    private void assertError(HttpResponse<String> response, String message) {
        assertEquals(400, response.statusCode(), response.body());
        assertEquals(message, server.json(response).get("error").asText());
    }

    @Test
    void hidingAPictureKeepsTheReadingAndBlocksTheFileUntilAllowedAgain() {
        ModerationRepositoryTest.readingWithPicture(math, "wikipedia", 1, "Chloroplast-new.jpg");
        String feed = "/api/readings?topics=" + math;
        assertEquals(ModerationRepositoryTest.PICTURE_URL,
                server.json(server.get(feed)).get("readings").get(0).get("image").get("url").asText());
        // admins see the picture and its credit before hiding it
        JsonNode row = server.json(server.get("/api/admin/readings?q=Math&source=wikipedia")).get("readings").get(0);
        assertEquals("Test Artist", row.get("image").get("artist").asText());
        assertEquals("https://commons.wikimedia.org/wiki/File:Chloroplast-new.jpg", row.get("image").get("filePage").asText());

        String hide = "/api/admin/readings/" + math + "/picture-hidden";
        // a picture belongs to one source's reading, so the source is required
        assertError(server.send("PUT", hide, "{\"reason\":\"Vandalized\"}"), AdminController.PICK_A_SOURCE);
        assertError(server.send("PUT", hide + "?source=all", "{\"reason\":\"Vandalized\"}"), AdminController.PICK_A_SOURCE);
        assertError(server.send("PUT", hide + "?source=evil", "{\"reason\":\"Vandalized\"}"), AdminController.BAD_READING_SOURCE);
        assertEquals(400, server.send("PUT", hide + "?source=wikipedia", "{\"reason\":\" \"}").statusCode());
        assertEquals(400, server.send("PUT", hide + "?source=wikipedia", "{\"reason\":\"two\\nlines\"}").statusCode());
        assertEquals(400, server.send("PUT", hide + "?source=wikipedia", "{\"reason\":\"x\",\"file\":\"Other.jpg\"}").statusCode());
        assertEquals(400, server.send("PUT", "/api/admin/readings/abc/picture-hidden?source=wikipedia", REASON).statusCode());
        assertEquals(404, server.send("PUT", hide + "?source=wikibooks", REASON).statusCode());
        assertEquals(404, server.send("PUT", "/api/admin/readings/999999/picture-hidden?source=wikipedia", REASON).statusCode());
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM blocked_commons_files"));

        assertEquals(204, server.send("PUT", hide + "?source=wikipedia", "{\"reason\":\"Vandalized\"}").statusCode());
        JsonNode reading = server.json(server.get(feed)).get("readings").get(0);
        assertEquals("Chloroplast", reading.get("title").asText());
        assertTrue(reading.get("image").isNull());
        assertTrue(server.json(server.get("/api/admin/readings?q=Math&source=wikipedia")).get("readings").get(0).get("image").isNull());

        JsonNode blocked = server.json(server.get("/api/admin/blocked-pictures")).get("pictures");
        assertEquals(1, blocked.size());
        assertEquals("Chloroplast-new.jpg", blocked.get(0).get("file").asText());
        assertEquals("Math - Wikipedia", blocked.get(0).get("hiddenFrom").asText());
        assertEquals("Vandalized", blocked.get(0).get("reason").asText());
        assertEquals("testadmin", blocked.get(0).get("blockedBy").asText());
        assertEquals("hide_picture", server.json(server.get("/api/admin/actions")).get("actions").get(0).get("action").asText());

        long id = blocked.get(0).get("id").asLong();
        for (String bad : new String[]{"abc", "0", "-1", "1.5", "99999999999999999999"}) {
            assertEquals(400, server.send("DELETE", "/api/admin/blocked-pictures/" + bad, null).statusCode(), bad);
        }
        assertEquals(404, server.send("DELETE", "/api/admin/blocked-pictures/" + (id + 1000), null).statusCode());
        assertEquals(204, server.send("DELETE", "/api/admin/blocked-pictures/" + id, null).statusCode());
        assertEquals(0, server.json(server.get("/api/admin/blocked-pictures")).get("pictures").size());
        assertEquals(404, server.send("DELETE", "/api/admin/blocked-pictures/" + id, null).statusCode());
        assertEquals("allow_picture", server.json(server.get("/api/admin/actions?action=allow_picture")).get("actions").get(0).get("action").asText());
    }

    @Test
    void pictureChangesFromOneAdminAreRateLimited() {
        for (int i = 0; i < AdminController.PICTURE_CHANGES_PER_ADMIN_PER_MINUTE; i++) {
            assertEquals(404, server.send("DELETE", "/api/admin/blocked-pictures/" + (i + 1), null).statusCode());
        }
        HttpResponse<String> refused = server.send("PUT", "/api/admin/readings/" + math + "/picture-hidden?source=wikipedia", REASON);
        assertEquals(429, refused.statusCode());
        // the rest of the admin page still works
        assertEquals(200, server.get("/api/admin/blocked-pictures").statusCode());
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
