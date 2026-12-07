package edu.cpsc488.brainfeed.review;

import com.fasterxml.jackson.databind.JsonNode;
import edu.cpsc488.brainfeed.ApiServer;
import edu.cpsc488.brainfeed.auth.AuthController;
import edu.cpsc488.brainfeed.auth.PasswordHasher;
import edu.cpsc488.brainfeed.auth.PasswordPolicy;
import edu.cpsc488.brainfeed.auth.SecurityLog;
import edu.cpsc488.brainfeed.auth.SecurityLogFile;
import edu.cpsc488.brainfeed.auth.SessionRepository;
import edu.cpsc488.brainfeed.auth.TestMfa;
import edu.cpsc488.brainfeed.auth.UserRepository;
import edu.cpsc488.brainfeed.db.TestDatabase;
import edu.cpsc488.brainfeed.progress.LeaderboardController;
import edu.cpsc488.brainfeed.progress.LeaderboardRepository;
import edu.cpsc488.brainfeed.progress.QuizAttemptRepository;
import edu.cpsc488.brainfeed.study.StudyController;
import edu.cpsc488.brainfeed.study.StudyGenerator;
import edu.cpsc488.brainfeed.study.StudyRepository;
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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

// "Review what you missed" over real HTTP, wired like App.java against a real database. First
// answers go through the real study endpoint, so the misses are made the same way as in the app.
class MissedQuestionApiTest {

    static final String VIDEO = MissedQuestionRepositoryTest.VIDEO;
    static final String LIST = "/api/me/missed-questions";
    static final String RETRY = LIST + "/" + VIDEO + "/answers";
    static final String DUE = "/api/me/review/due";
    static final String REGISTER = "{\"email\":\"test@sru.edu\",\"username\":\"testuser\",\"password\":\"quiet lemon river walk\"}";
    static final String REGISTER_OTHER = "{\"email\":\"other@sru.edu\",\"username\":\"otheruser\",\"password\":\"quiet lemon river walk\"}";
    // question 0's answer is option 1 (see MissedQuestionRepositoryTest.QUIZ)
    static final String RIGHT = "{\"question\":0,\"choice\":1}";
    static final String WRONG = "{\"question\":0,\"choice\":2}";

    @TempDir
    Path folder;

    ApiServer server;

    @BeforeEach
    void setUp() {
        TestDatabase.reset();
        var data = TestDatabase.get();
        AuthController auth = new AuthController(new UserRepository(data),
                new SessionRepository(data, Duration.ofDays(7), Duration.ofHours(24)),
                new PasswordHasher(new byte[32], 2), new PasswordPolicy(password -> false), TestMfa.service(data), false);
        StudyRepository studyRepository = new StudyRepository(data);
        // no LLM: the quiz is put in by hand
        StudyGenerator generator = new StudyGenerator(studyRepository, null, id -> Optional.empty(), Runnable::run);
        StudyController study = new StudyController(generator, studyRepository, auth, new QuizAttemptRepository(data));
        LeaderboardController leaderboard = new LeaderboardController(new LeaderboardRepository(data), auth);
        MissedQuestionController missed = new MissedQuestionController(new MissedQuestionRepository(data), auth);
        server = new ApiServer(routes -> {
            auth.register(routes);
            study.register(routes);
            leaderboard.register(routes);
            missed.register(routes);
        });
        MissedQuestionRepositoryTest.addQuizVideo(VIDEO, "Algebra 2");
    }

    @AfterEach
    void stop() {
        server.close();
    }

    private HttpResponse<String> firstAnswer(String json) {
        return server.send("POST", "/api/videos/" + VIDEO + "/study/answers", json);
    }

    private HttpResponse<String> retry(String json) {
        return server.send("POST", RETRY, json);
    }

    private int listed() {
        HttpResponse<String> response = server.get(LIST);
        assertEquals(200, response.statusCode(), response.body());
        return server.json(response).get("total").asInt();
    }

    /** Signs up and misses question 0. */
    private void signUpAndMiss() {
        server.send("POST", "/api/auth/register", REGISTER);
        assertEquals(200, firstAnswer(WRONG).statusCode());
    }

    @Test
    void guestsGet401() {
        assertEquals(401, server.get(LIST).statusCode());
        assertEquals(401, retry(RIGHT).statusCode());
        assertEquals(0, MissedQuestionRepositoryTest.clears());
    }

    @Test
    void theListShowsMyMissButNeverTheAnswer() {
        signUpAndMiss();
        HttpResponse<String> response = server.get(LIST);
        assertEquals(200, response.statusCode());
        assertFalse(response.body().contains("answerIndex"));
        assertFalse(response.body().contains("explanation"));
        assertFalse(response.body().contains("Photosynthesis uses sunlight."));

        JsonNode body = server.json(response);
        assertEquals(1, body.get("total").asInt());
        JsonNode topic = body.get("topics").get(0);
        assertEquals(TestDatabase.topicId("Algebra 2"), topic.get("topicId").asInt());
        assertEquals("Algebra 2", topic.get("topic").asText());
        assertEquals("Math", topic.get("subject").asText());
        JsonNode question = topic.get("questions").get(0);
        assertEquals(VIDEO, question.get("youtubeId").asText());
        assertEquals("Video " + VIDEO, question.get("videoTitle").asText());
        assertEquals("Test Channel", question.get("creator").asText());
        assertEquals(0, question.get("questionIndex").asInt());
        assertEquals("What do plants use?", question.get("question").asText());
        assertEquals(4, question.get("options").size());
        assertEquals(2, question.get("yourChoice").asInt());
        assertTrue(question.get("missedAt").asText().endsWith("Z"), question.get("missedAt").asText());
        // a miss made just now isn't due for 10 minutes; the list says so instead of hiding it
        assertTrue(question.get("dueAt").asText().endsWith("Z"), question.get("dueAt").asText());
        assertFalse(question.get("due").asBoolean());
        assertEquals(0, body.get("due").asInt());
    }

    @Test
    void theListCountsWhatsDueTheSameWayAsTheFeed() {
        signUpAndMiss();
        firstAnswer("{\"question\":1,\"choice\":3}");
        ageMisses(11);
        JsonNode body = server.json(server.get(LIST));
        assertEquals(2, body.get("total").asInt());
        assertEquals(2, body.get("due").asInt());
        assertEquals(due("").size(), body.get("due").asInt());

        // a wrong retry from the Review tab's "All" list pushes it back for both
        server.json(retry("{\"question\":0,\"choice\":3}"));
        body = server.json(server.get(LIST));
        assertEquals(2, body.get("total").asInt());
        assertEquals(1, body.get("due").asInt());
        assertEquals(1, due("").size());
    }

    @Test
    void wrongRetryKeepsItAndCorrectRetryClearsIt() {
        signUpAndMiss();
        HttpResponse<String> wrong = retry("{\"question\":0,\"choice\":3}");
        assertEquals(200, wrong.statusCode());
        JsonNode body = server.json(wrong);
        assertFalse(body.get("correct").asBoolean());
        assertFalse(body.get("cleared").asBoolean());
        assertEquals(1, body.get("answerIndex").asInt());
        assertEquals("Photosynthesis uses sunlight.", body.get("explanation").asText());
        assertTrue(body.get("dueAt").asText().endsWith("Z"), body.toString());
        assertEquals(1, listed());

        HttpResponse<String> right = retry(RIGHT);
        assertEquals(200, right.statusCode());
        body = server.json(right);
        assertTrue(body.get("correct").asBoolean());
        assertTrue(body.get("cleared").asBoolean());
        assertTrue(body.get("dueAt").isNull());
        assertEquals(0, listed());
        // gone for good
        assertEquals(404, retry(RIGHT).statusCode());
    }

    @Test
    void aMissedTrueFalseQuestionShowsItsTypeAndOnlyTakesTrueOrFalse() {
        // question 0 becomes true/false with the answer False
        TestDatabase.exec("""
                UPDATE video_study SET questions = jsonb_set(questions, '{0}', '{"type":"true_false",
                    "question":"Plants use sand to make food.","options":["True","False"],"answerIndex":1,
                    "explanation":"They use sunlight."}')""");
        server.send("POST", "/api/auth/register", REGISTER);
        assertEquals(200, firstAnswer("{\"question\":0,\"choice\":0}").statusCode());
        assertEquals(400, firstAnswer("{\"question\":0,\"choice\":2}").statusCode());

        JsonNode question = server.json(server.get(LIST)).get("topics").get(0).get("questions").get(0);
        assertEquals("true_false", question.get("type").asText());
        assertEquals(2, question.get("options").size());
        ageMisses(11);
        assertEquals("true_false", due("").get(0).get("type").asText());

        // 2 and 3 aren't options here: a 400, and the miss isn't pushed back
        assertEquals(400, retry("{\"question\":0,\"choice\":2}").statusCode());
        assertEquals(400, retry("{\"question\":0,\"choice\":3}").statusCode());
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM missed_question_schedule"));
        JsonNode right = server.json(retry("{\"question\":0,\"choice\":1}"));
        assertTrue(right.get("cleared").asBoolean());
    }

    @Test
    void missedQuestionsFromOlderQuizzesAreMultipleChoice() {
        signUpAndMiss();
        JsonNode question = server.json(server.get(LIST)).get("topics").get(0).get("questions").get(0);
        assertEquals("multiple_choice", question.get("type").asText());
    }

    private JsonNode due(String query) {
        HttpResponse<String> response = server.get(DUE + query);
        assertEquals(200, response.statusCode(), response.body());
        return server.json(response).get("questions");
    }

    // As if every first answer was given this many minutes ago.
    private static void ageMisses(int minutes) {
        TestDatabase.exec("UPDATE quiz_attempts SET answered_at = now() - make_interval(mins => ?)", minutes);
    }

    @Test
    void guestsGetNoDueQuestions() {
        assertEquals(401, server.get(DUE).statusCode());
        assertEquals(401, server.get(DUE + "?limit=3").statusCode());
    }

    @Test
    void aMissIsDueAfterTenMinutesAndNeverShowsTheAnswer() {
        signUpAndMiss();
        assertEquals(0, due("").size());
        ageMisses(11);

        HttpResponse<String> response = server.get(DUE);
        assertEquals(200, response.statusCode());
        assertFalse(response.body().contains("answerIndex"));
        assertFalse(response.body().contains("explanation"));
        assertFalse(response.body().contains("Photosynthesis uses sunlight."));
        JsonNode question = server.json(response).get("questions").get(0);
        assertEquals(VIDEO, question.get("youtubeId").asText());
        assertEquals("Video " + VIDEO, question.get("videoTitle").asText());
        assertEquals("Test Channel", question.get("creator").asText());
        assertEquals(0, question.get("questionIndex").asInt());
        assertEquals("What do plants use?", question.get("question").asText());
        assertEquals(4, question.get("options").size());
        assertEquals(2, question.get("yourChoice").asInt());
        assertEquals(0, question.get("misses").asInt());
        assertTrue(question.get("missedAt").asText().endsWith("Z"));
    }

    @Test
    void aWrongRetryFromTheFeedPushesItBackAndARightOneClearsIt() {
        signUpAndMiss();
        firstAnswer("{\"question\":1,\"choice\":3}");
        ageMisses(11);
        assertEquals(2, due("").size());

        // the feed card answers through the same retry endpoint as the Review tab
        JsonNode wrong = server.json(retry("{\"question\":0,\"choice\":3}"));
        assertFalse(wrong.get("correct").asBoolean());
        JsonNode left = due("");
        assertEquals(1, left.size());
        assertEquals(1, left.get(0).get("questionIndex").asInt());
        // still on the Review tab's list, just not due
        assertEquals(2, listed());

        assertTrue(server.json(retry("{\"question\":1,\"choice\":0}")).get("cleared").asBoolean());
        assertEquals(0, due("").size());
        assertEquals(1, listed());
    }

    @Test
    void theLimitPicksHowManyAndBadOnesAre400() {
        signUpAndMiss();
        firstAnswer("{\"question\":1,\"choice\":3}");
        firstAnswer("{\"question\":2,\"choice\":0}");
        ageMisses(11);
        assertEquals(3, due("").size());
        assertEquals(1, due("?limit=1").size());
        assertEquals(3, due("?limit=" + MissedQuestionRepository.MAX_DUE).size());
        for (String bad : List.of("?limit=0", "?limit=-1", "?limit=21", "?limit=abc", "?limit=1.5",
                "?limit=99999999999999999999", "?limit=%2B5")) {
            HttpResponse<String> response = server.get(DUE + bad);
            assertEquals(400, response.statusCode(), bad);
            assertFalse(response.body().contains("SQL"), bad);
        }
    }

    @Test
    void someoneElsesMissesAreNeverDueForMe() {
        signUpAndMiss();
        server.clearCookies();
        server.send("POST", "/api/auth/register", REGISTER_OTHER);
        ageMisses(11);
        assertEquals(0, due("").size());
    }

    @Test
    void retriesNeverChangeTheLeaderboardOrScores() {
        signUpAndMiss();
        // a right first answer, so there are points and a streak to protect
        firstAnswer("{\"question\":1,\"choice\":0}");
        String board = server.get("/api/leaderboard").body();
        String scores = MissedQuestionRepositoryTest.scores();

        retry("{\"question\":0,\"choice\":3}");
        retry(RIGHT);

        assertEquals(board, server.get("/api/leaderboard").body());
        assertEquals(scores, MissedQuestionRepositoryTest.scores());
        assertEquals(10, TestDatabase.number("SELECT sum(points) FROM quiz_attempts"));
    }

    @Test
    void badInputIs400NeverA500() {
        signUpAndMiss();
        for (String bad : List.of("", "{", "null", "[]", "{}", "\"x\"",
                "{\"question\":\"0\",\"choice\":1}", "{\"question\":0,\"choice\":\"1\"}",
                "{\"question\":0.5,\"choice\":1}", "{\"question\":0,\"choice\":1.0}",
                "{\"question\":null,\"choice\":1}", "{\"question\":0,\"choice\":null}", "{\"question\":0}",
                "{\"question\":5,\"choice\":1}", "{\"question\":-1,\"choice\":1}", "{\"question\":0,\"choice\":4}",
                "{\"question\":0,\"choice\":99999999999}",
                "{\"question\":0,\"choice\":1,\"userId\":1}", "{\"question\":0,\"choice\":1,\"correct\":true}")) {
            HttpResponse<String> response = retry(bad);
            assertEquals(400, response.statusCode(), bad);
            assertFalse(response.body().contains("SQL"), bad);
        }
        assertEquals(400, server.send("POST", LIST + "/bad.id/answers", RIGHT).statusCode());
        assertEquals(400, server.send("POST", LIST + "/video0000001/answers", RIGHT).statusCode());
        assertEquals(0, MissedQuestionRepositoryTest.clears());
        assertEquals(1, listed());
    }

    @Test
    void everyNotOnMyListCaseIsTheSame404() {
        signUpAndMiss();
        firstAnswer("{\"question\":1,\"choice\":0}");
        List<HttpResponse<String>> responses = new ArrayList<>();
        // answered right, never answered, a video we don't have
        responses.add(retry("{\"question\":1,\"choice\":0}"));
        responses.add(retry("{\"question\":2,\"choice\":3}"));
        responses.add(server.send("POST", LIST + "/video000009/answers", RIGHT));
        // someone else's miss
        server.clearCookies();
        server.send("POST", "/api/auth/register", REGISTER_OTHER);
        responses.add(retry(RIGHT));
        // already cleared
        firstAnswer(WRONG);
        retry(RIGHT);
        responses.add(retry(RIGHT));
        // the quiz was deleted (banned or rewritten)
        TestDatabase.exec("DELETE FROM video_study WHERE youtube_id = ?", VIDEO);
        server.clearCookies();
        server.send("POST", "/api/auth/login", "{\"email\":\"test@sru.edu\",\"password\":\"quiet lemon river walk\"}");
        responses.add(retry(RIGHT));

        for (HttpResponse<String> response : responses) {
            assertEquals(404, response.statusCode(), response.body());
            assertEquals("That question isn't in your review list.", server.json(response).get("error").asText());
        }
    }

    @Test
    void twentyCorrectRetriesAtOnceGiveOne200AndThe404Rest() throws Exception {
        signUpAndMiss();
        ExecutorService pool = Executors.newFixedThreadPool(20);
        CountDownLatch start = new CountDownLatch(1);
        int ok = 0;
        int notFound = 0;
        try {
            List<Future<HttpResponse<String>>> sent = new ArrayList<>();
            for (int i = 0; i < 20; i++) {
                sent.add(pool.submit(() -> {
                    start.await();
                    return retry(RIGHT);
                }));
            }
            start.countDown();
            for (Future<HttpResponse<String>> response : sent) {
                int status = response.get().statusCode();
                if (status == 200) {
                    assertTrue(server.json(response.get()).get("cleared").asBoolean());
                    ok++;
                } else {
                    assertEquals(404, status);
                    notFound++;
                }
            }
        } finally {
            pool.shutdown();
        }
        assertEquals(1, ok);
        assertEquals(19, notFound);
        assertEquals(1, MissedQuestionRepositoryTest.clears());
    }

    @Test
    void tooManyRetriesGetA429AndALogLine() {
        SecurityLogFile file = new SecurityLogFile(folder.resolve("security.log"), 1_000_000);
        // SecurityLog is static, like in App; undone below so other tests don't write here
        SecurityLog.writeTo(file);
        try {
            signUpAndMiss();
            // bad requests count too, since the limit is checked before the input
            for (int i = 0; i < MissedQuestionController.RETRIES_PER_USER_PER_MINUTE; i++) {
                retry("{}");
            }
            assertEquals(429, retry(RIGHT).statusCode());
            assertEquals(0, MissedQuestionRepositoryTest.clears());
            assertTrue(file.readRecent(20).stream()
                    .anyMatch(e -> e.event().equals("missed_question_retry_rate_limited") && e.outcome().equals("failure")));
        } finally {
            SecurityLog.writeTo(null);
        }
    }

    @Test
    void oneUsersRefusedRetriesDontUseUpTheSharedIpLimit() {
        // a class shares one IP, so one student hammering the button mustn't lock out the rest
        signUpAndMiss();
        for (int i = 0; i < MissedQuestionController.RETRIES_PER_IP_PER_MINUTE; i++) {
            retry("{}");
        }
        assertEquals(429, retry(RIGHT).statusCode());
        server.clearCookies();
        server.send("POST", "/api/auth/register", REGISTER_OTHER);
        assertEquals(200, firstAnswer(WRONG).statusCode());
        assertEquals(200, retry(RIGHT).statusCode());
        assertEquals(1, MissedQuestionRepositoryTest.clears());
    }

    @Test
    void retriesNeedJsonFromOurSite() {
        signUpAndMiss();
        HttpResponse<String> form = server.send(server.builder(RETRY)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString("question=0&choice=1")));
        assertEquals(415, form.statusCode());
        HttpResponse<String> crossSite = server.send(server.builder(RETRY)
                .header("Content-Type", "application/json")
                .header("Origin", "https://outside.example")
                .POST(HttpRequest.BodyPublishers.ofString(RIGHT)));
        assertEquals(403, crossSite.statusCode());
        assertEquals(413, retry("{\"question\":0,\"choice\":1,\"x\":\"" + "x".repeat(17000) + "\"}").statusCode());
        assertEquals(0, MissedQuestionRepositoryTest.clears());
        assertEquals(1, listed());
    }
}
