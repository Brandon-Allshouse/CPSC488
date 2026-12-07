package edu.cpsc488.brainfeed.mastery;

import com.fasterxml.jackson.databind.JsonNode;
import edu.cpsc488.brainfeed.ApiServer;
import edu.cpsc488.brainfeed.auth.AuthController;
import edu.cpsc488.brainfeed.auth.PasswordHasher;
import edu.cpsc488.brainfeed.auth.PasswordPolicy;
import edu.cpsc488.brainfeed.auth.SessionRepository;
import edu.cpsc488.brainfeed.auth.TestMfa;
import edu.cpsc488.brainfeed.auth.UserRepository;
import edu.cpsc488.brainfeed.db.TestDatabase;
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
import java.util.Optional;

import static edu.cpsc488.brainfeed.mastery.MasteryTestData.ANSWER_BY_QUESTION;
import static edu.cpsc488.brainfeed.mastery.MasteryTestData.WRONG;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

// Topic mastery over real HTTP, wired like App.java against a real database. First answers go
// through the real quiz endpoint, so levels come from answers made the same way as in the app.
class MasteryApiTest {

    static final String OVERVIEW = "/api/me/mastery";
    static final String REGISTER = "{\"email\":\"test@sru.edu\",\"username\":\"testuser\",\"password\":\"quiet lemon river walk\"}";
    static final String REGISTER_OTHER = "{\"email\":\"other@sru.edu\",\"username\":\"otheruser\",\"password\":\"quiet lemon river walk\"}";
    static final String LOGIN = "{\"email\":\"test@sru.edu\",\"password\":\"quiet lemon river walk\"}";

    ApiServer server;
    int algebra;

    @BeforeEach
    void setUp() {
        TestDatabase.reset();
        var data = TestDatabase.get();
        AuthController auth = new AuthController(new UserRepository(data),
                new SessionRepository(data, Duration.ofDays(7), Duration.ofHours(24)),
                new PasswordHasher(new byte[32], 2), new PasswordPolicy(password -> false), TestMfa.service(data), false);
        StudyRepository studyRepository = new StudyRepository(data);
        // no LLM: the quizzes are put in by hand
        StudyGenerator generator = new StudyGenerator(studyRepository, null, id -> Optional.empty(), Runnable::run);
        StudyController study = new StudyController(generator, studyRepository, auth, new QuizAttemptRepository(data));
        MasteryController mastery = new MasteryController(new MasteryRepository(data), auth);
        server = new ApiServer(routes -> {
            auth.register(routes);
            study.register(routes);
            mastery.register(routes);
        });
        algebra = TestDatabase.topicId("Algebra 2");
        MasteryTestData.quizVideo("video000001", "Algebra 2");
        MasteryTestData.quizVideo("video000002", "Algebra 2");
    }

    @AfterEach
    void stop() {
        server.close();
    }

    static String startPath(int topicId) {
        return "/api/me/mastery/topics/" + topicId + "/checkpoint";
    }

    static String placementPath(int topicId) {
        return "/api/me/mastery/topics/" + topicId + "/placement";
    }

    static String answerPath(long checkpointId) {
        return "/api/me/mastery/checkpoints/" + checkpointId + "/answers";
    }

    static String answerBody(int question, int choice) {
        return "{\"question\":" + question + ",\"choice\":" + choice + "}";
    }

    private void quizAnswer(String youtubeId, int question, int choice) {
        HttpResponse<String> response = server.send("POST", "/api/videos/" + youtubeId + "/study/answers",
                answerBody(question, choice));
        assertEquals(200, response.statusCode(), response.body());
    }

    /** Signs up and gets three right first answers across two videos, which unlocks level 2. */
    private void signUpAndUnlock() {
        server.send("POST", "/api/auth/register", REGISTER);
        quizAnswer("video000001", 0, 1);
        quizAnswer("video000001", 1, 0);
        quizAnswer("video000002", 0, 1);
    }

    private JsonNode overview() {
        HttpResponse<String> response = server.get(OVERVIEW);
        assertEquals(200, response.statusCode(), response.body());
        return server.json(response);
    }

    private JsonNode start() {
        HttpResponse<String> response = server.send("POST", startPath(algebra), null);
        assertEquals(200, response.statusCode(), response.body());
        return server.json(response).get("checkpoint");
    }

    @Test
    void guestsGet401() {
        assertEquals(401, server.get(OVERVIEW).statusCode());
        assertEquals(401, server.send("POST", startPath(algebra), null).statusCode());
        assertEquals(401, server.send("POST", placementPath(algebra), null).statusCode());
        assertEquals(401, server.send("POST", answerPath(1), answerBody(0, 1)).statusCode());
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM mastery_checkpoints"));
    }

    @Test
    void theOverviewGroupsTopicsUnderTheirSubject() {
        signUpAndUnlock();
        JsonNode body = overview();
        assertEquals(5, body.get("maxLevel").asInt());
        assertTrue(body.get("openCheckpoint").isNull());
        assertEquals(1, body.get("summary").get("topics").asInt());
        assertEquals(1, body.get("summary").get("ready").asInt());
        JsonNode math = body.get("subjects").get(0);
        assertEquals("Math", math.get("subject").asText());
        assertTrue(math.get("own").isNull());
        JsonNode topic = math.get("topics").get(0);
        assertEquals("Algebra 2", topic.get("topic").asText());
        assertEquals(1, topic.get("level").asInt());
        assertEquals(3, topic.get("rightAnswers").asInt());
        assertEquals(3, topic.get("rightNeeded").asInt());
        assertEquals(2, topic.get("videos").asInt());
        assertEquals("ready", topic.get("status").asText());
    }

    @Test
    void aWholeCheckpointRaisesTheLevelWithoutScoring() {
        signUpAndUnlock();
        long points = TestDatabase.number("SELECT sum(points) FROM quiz_attempts");
        long answers = TestDatabase.number("SELECT count(*) FROM quiz_attempts");

        HttpResponse<String> started = server.send("POST", startPath(algebra), null);
        assertEquals(200, started.statusCode());
        // the questions come without the answers
        assertFalse(started.body().contains("answerIndex"));
        assertFalse(started.body().contains("Photosynthesis uses sunlight."));
        JsonNode checkpoint = server.json(started).get("checkpoint");
        assertFalse(server.json(started).get("resumed").asBoolean());
        assertEquals(2, checkpoint.get("toLevel").asInt());
        assertEquals(4, checkpoint.get("passMark").asInt());
        assertEquals(5, checkpoint.get("questions").size());

        JsonNode last = null;
        for (JsonNode question : checkpoint.get("questions")) {
            int choice = ANSWER_BY_QUESTION.get(question.get("question").asText());
            HttpResponse<String> response = server.send("POST", answerPath(checkpoint.get("id").asLong()),
                    answerBody(question.get("position").asInt(), choice));
            assertEquals(200, response.statusCode(), response.body());
            last = server.json(response);
            assertTrue(last.get("correct").asBoolean());
            assertEquals(choice, last.get("answerIndex").asInt());
        }
        assertTrue(last.get("finished").asBoolean());
        assertEquals("passed", last.get("result").asText());
        assertEquals(2, last.get("level").asInt());
        assertEquals(5, last.get("right").asInt());

        assertEquals(2, overview().get("subjects").get(0).get("topics").get(0).get("level").asInt());
        assertEquals(points, TestDatabase.number("SELECT sum(points) FROM quiz_attempts"));
        assertEquals(answers, TestDatabase.number("SELECT count(*) FROM quiz_attempts"));
    }

    @Test
    void aWrongAnswerShowsTheRightOneAndTheExplanation() {
        signUpAndUnlock();
        JsonNode checkpoint = start();
        JsonNode first = checkpoint.get("questions").get(0);
        HttpResponse<String> response = server.send("POST", answerPath(checkpoint.get("id").asLong()),
                answerBody(first.get("position").asInt(), WRONG));
        JsonNode body = server.json(response);
        assertFalse(body.get("correct").asBoolean());
        assertEquals((int) ANSWER_BY_QUESTION.get(first.get("question").asText()), body.get("answerIndex").asInt());
        assertFalse(body.get("explanation").asText().isBlank());
        assertFalse(body.get("finished").asBoolean());
        assertTrue(body.get("result").isNull());
        // answering it again is a 409
        assertEquals(409, server.send("POST", answerPath(checkpoint.get("id").asLong()),
                answerBody(first.get("position").asInt(), 1)).statusCode());
    }

    @Test
    void aTrueFalseQuestionOnlyTakesTrueOrFalse() {
        signUpAndUnlock();
        // every question becomes true/false, answer False
        TestDatabase.exec("""
                UPDATE video_study SET questions = (SELECT jsonb_agg(jsonb_build_object('type', 'true_false',
                    'question', 'Plants need light.', 'options', jsonb_build_array('True', 'False'), 'answerIndex', 1,
                    'explanation', 'They do.')) FROM generate_series(1, 3))""");
        JsonNode checkpoint = start();
        JsonNode first = checkpoint.get("questions").get(0);
        assertEquals("true_false", first.get("type").asText());
        assertEquals(2, first.get("options").size());
        String path = answerPath(checkpoint.get("id").asLong());
        int position = first.get("position").asInt();
        assertEquals(400, server.send("POST", path, answerBody(position, 2)).statusCode());
        assertEquals(400, server.send("POST", path, answerBody(position, 3)).statusCode());
        // refused, not dropped: it can still be answered
        HttpResponse<String> response = server.send("POST", path, answerBody(position, 1));
        assertEquals(200, response.statusCode(), response.body());
        assertTrue(server.json(response).get("correct").asBoolean());
        assertFalse(server.json(response).get("dropped").asBoolean());
    }

    @Test
    void startingAgainResumes() {
        signUpAndUnlock();
        long id = start().get("id").asLong();
        HttpResponse<String> again = server.send("POST", startPath(algebra), null);
        assertEquals(200, again.statusCode());
        assertTrue(server.json(again).get("resumed").asBoolean());
        assertEquals(id, server.json(again).get("checkpoint").get("id").asLong());
        assertEquals(id, overview().get("openCheckpoint").get("id").asLong());
    }

    @Test
    void someoneElsesCheckpointIsA404LikeAMissingOne() {
        signUpAndUnlock();
        long mine = start().get("id").asLong();
        server.clearCookies();
        server.send("POST", "/api/auth/register", REGISTER_OTHER);
        HttpResponse<String> theirs = server.send("POST", answerPath(mine), answerBody(0, 1));
        HttpResponse<String> missing = server.send("POST", answerPath(mine + 1000), answerBody(0, 1));
        assertEquals(404, theirs.statusCode());
        assertEquals(404, missing.statusCode());
        assertEquals(theirs.body(), missing.body());
        assertEquals(0, TestDatabase.number("SELECT count(choice) FROM mastery_checkpoint_questions"));
        // and they can't see it in their overview
        assertTrue(overview().get("openCheckpoint").isNull());
        assertEquals(0, overview().get("subjects").size());

        // it's still mine to answer
        server.clearCookies();
        server.send("POST", "/api/auth/login", LOGIN);
        assertEquals(200, server.send("POST", answerPath(mine), answerBody(0, 1)).statusCode());
    }

    @Test
    void aTopicWithoutALevelIsA404AndALockedOneA409() {
        server.send("POST", "/api/auth/register", REGISTER);
        assertEquals(404, server.send("POST", startPath(algebra), null).statusCode());
        quizAnswer("video000001", 0, 1);
        HttpResponse<String> locked = server.send("POST", startPath(algebra), null);
        assertEquals(409, locked.statusCode());
        assertTrue(server.json(locked).get("error").asText().contains("to unlock the level 2 checkpoint"));
        assertEquals(404, server.send("POST", startPath(999999), null).statusCode());
    }

    @Test
    void badInputIsA400() {
        signUpAndUnlock();
        long id = start().get("id").asLong();
        for (String topic : new String[]{"abc", "0", "-1", "1.5", "99999999999"}) {
            assertEquals(400, server.send("POST", "/api/me/mastery/topics/" + topic + "/checkpoint", null).statusCode(), topic);
        }
        for (String checkpoint : new String[]{"abc", "0", "-1", "99999999999999999999"}) {
            assertEquals(400, server.send("POST", "/api/me/mastery/checkpoints/" + checkpoint + "/answers",
                    answerBody(0, 1)).statusCode(), checkpoint);
        }
        String path = answerPath(id);
        for (String body : new String[]{"{\"question\":\"0\",\"choice\":1}", "{\"question\":0,\"choice\":1.5}",
                "{\"question\":5,\"choice\":1}", "{\"question\":0,\"choice\":4}", "{\"question\":0}",
                "{\"question\":0,\"choice\":1,\"correct\":true}", "{\"question\":null,\"choice\":1}", "[]"}) {
            assertEquals(400, server.send("POST", path, body).statusCode(), body);
        }
        assertEquals(0, TestDatabase.number("SELECT count(choice) FROM mastery_checkpoint_questions"));
    }

    @Test
    void answersNeedJsonFromOurSite() {
        signUpAndUnlock();
        long id = start().get("id").asLong();
        HttpResponse<String> form = server.send(server.builder(answerPath(id))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString("question=0&choice=1")));
        assertEquals(415, form.statusCode());
        HttpResponse<String> crossSite = server.send(server.builder(answerPath(id))
                .header("Content-Type", "application/json")
                .header("Origin", "https://outside.example")
                .POST(HttpRequest.BodyPublishers.ofString(answerBody(0, 1))));
        assertEquals(403, crossSite.statusCode());
        assertEquals(0, TestDatabase.number("SELECT count(choice) FROM mastery_checkpoint_questions"));
    }

    @Test
    void answersAreRateLimitedPerAccount() {
        signUpAndUnlock();
        long id = start().get("id").asLong();
        // junk counts too, so a flood of bad requests is limited
        for (int i = 0; i < MasteryController.ANSWERS_PER_USER_PER_MINUTE; i++) {
            assertEquals(400, server.send("POST", answerPath(id), "{}").statusCode());
        }
        assertEquals(429, server.send("POST", answerPath(id), answerBody(0, 1)).statusCode());
    }

    @Test
    void startsAreRateLimitedPerAccount() {
        signUpAndUnlock();
        for (int i = 0; i < MasteryController.STARTS_PER_USER_PER_MINUTE; i++) {
            server.send("POST", "/api/me/mastery/topics/abc/checkpoint", null);
        }
        assertEquals(429, server.send("POST", startPath(algebra), null).statusCode());
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM mastery_checkpoints"));
    }

    // ---- Placements

    /** Signs up, follows Algebra 2 and gives it a third quiz video, so a placement can start. */
    private void signUpAndFollowAlgebra() {
        server.send("POST", "/api/auth/register", REGISTER);
        TestDatabase.exec("INSERT INTO user_interests (user_id, topic_id) SELECT id, ? FROM users WHERE username = 'testuser'",
                algebra);
        MasteryTestData.quizVideo("video000003", "Algebra 2");
    }

    @Test
    void aPassedPlacementGoesStraightToLevelTwoWithoutScoring() {
        signUpAndFollowAlgebra();
        JsonNode offered = overview().get("placements").get(0);
        assertEquals(algebra, offered.get("topicId").asInt());
        assertEquals("ready", offered.get("status").asText());
        assertEquals(0, offered.get("level").asInt());
        assertEquals(2, offered.get("toLevel").asInt());

        HttpResponse<String> started = server.send("POST", placementPath(algebra), null);
        assertEquals(200, started.statusCode(), started.body());
        assertFalse(started.body().contains("answerIndex"));
        assertFalse(started.body().contains("Photosynthesis uses sunlight."));
        JsonNode checkpoint = server.json(started).get("checkpoint");
        assertEquals("placement", checkpoint.get("kind").asText());
        assertEquals(0, checkpoint.get("fromLevel").asInt());
        assertEquals(2, checkpoint.get("toLevel").asInt());
        assertEquals(5, checkpoint.get("questions").size());
        assertEquals("placement", overview().get("openCheckpoint").get("kind").asText());

        JsonNode last = null;
        for (JsonNode question : checkpoint.get("questions")) {
            HttpResponse<String> response = server.send("POST", answerPath(checkpoint.get("id").asLong()),
                    answerBody(question.get("position").asInt(), ANSWER_BY_QUESTION.get(question.get("question").asText())));
            assertEquals(200, response.statusCode(), response.body());
            last = server.json(response);
        }
        assertEquals("passed", last.get("result").asText());
        assertEquals(2, last.get("level").asInt());

        JsonNode after = overview();
        assertEquals(2, after.get("subjects").get(0).get("topics").get(0).get("level").asInt());
        assertEquals(0, after.get("placements").size());
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM quiz_attempts"));
    }

    @Test
    void aSecondPlacementTheSameDayIsA409() {
        signUpAndFollowAlgebra();
        JsonNode checkpoint = server.json(server.send("POST", placementPath(algebra), null)).get("checkpoint");
        for (JsonNode question : checkpoint.get("questions")) {
            server.send("POST", answerPath(checkpoint.get("id").asLong()), answerBody(question.get("position").asInt(), WRONG));
        }
        HttpResponse<String> again = server.send("POST", placementPath(algebra), null);
        assertEquals(409, again.statusCode());
        assertTrue(server.json(again).get("error").asText().startsWith("You can take another Algebra 2 placement in"));
        assertEquals("wait", overview().get("placements").get(0).get("status").asText());
    }

    @Test
    void aPlacementInATopicIDontFollowIsA404() {
        server.send("POST", "/api/auth/register", REGISTER);
        MasteryTestData.quizVideo("video000003", "Algebra 2");
        HttpResponse<String> response = server.send("POST", placementPath(algebra), null);
        assertEquals(404, response.statusCode());
        assertEquals(MasteryController.NOT_FOLLOWED, server.json(response).get("error").asText());
        // a made-up topic gets the same answer
        assertEquals(response.body(), server.send("POST", placementPath(999999), null).body());
        assertEquals(0, overview().get("placements").size());
    }

    @Test
    void tooFewVideosForAPlacementIsA409SayingWhy() {
        server.send("POST", "/api/auth/register", REGISTER);
        TestDatabase.exec("INSERT INTO user_interests (user_id, topic_id) SELECT id, ? FROM users WHERE username = 'testuser'",
                algebra);
        HttpResponse<String> response = server.send("POST", placementPath(algebra), null);
        assertEquals(409, response.statusCode());
        assertEquals(Placement.needsVideosHint("Algebra 2", 2), server.json(response).get("error").asText());
    }

    @Test
    void badPlacementIdsAreA400() {
        signUpAndFollowAlgebra();
        for (String topic : new String[]{"abc", "0", "-1", "1.5", "99999999999", "%201"}) {
            assertEquals(400, server.send("POST", "/api/me/mastery/topics/" + topic + "/placement", null).statusCode(), topic);
        }
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM mastery_checkpoints"));
    }

    @Test
    void placementStartsShareTheStartLimit() {
        signUpAndFollowAlgebra();
        for (int i = 0; i < MasteryController.STARTS_PER_USER_PER_MINUTE; i++) {
            server.send("POST", "/api/me/mastery/topics/abc/checkpoint", null);
        }
        assertEquals(429, server.send("POST", placementPath(algebra), null).statusCode());
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM mastery_checkpoints"));
    }
}
