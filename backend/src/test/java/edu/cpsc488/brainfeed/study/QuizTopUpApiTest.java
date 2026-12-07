package edu.cpsc488.brainfeed.study;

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
import edu.cpsc488.brainfeed.review.MissedQuestionController;
import edu.cpsc488.brainfeed.review.MissedQuestionRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

// Quizzes went from 2 questions to 5. An old quiz is topped up in place, over real HTTP against a
// real database, and answers already given (points, misses) must still mean the same questions.
class QuizTopUpApiTest {

    static final String VIDEO = "video000001";
    static final String REGISTER = "{\"email\":\"test@sru.edu\",\"username\":\"testuser\",\"password\":\"quiet lemon river walk\"}";
    // a quiz saved by the 2-question prompt: no quiz_version, answers are option 1 then option 0
    static final String OLD_QUIZ = """
            [{"question":"What do plants use?","options":["Sand","Sunlight","Salt","Rocks"],"answerIndex":1,"explanation":"Photosynthesis uses sunlight."},
             {"question":"Where does it happen?","options":["Leaves","Roots","Seeds","Soil"],"answerIndex":0,"explanation":"Leaves have chloroplasts."}]
            """;

    ApiServer server;
    StudyGeneratorTest.FakeLlm llm;

    @BeforeEach
    void setUp() {
        TestDatabase.reset();
        var data = TestDatabase.get();
        AuthController auth = new AuthController(new UserRepository(data),
                new SessionRepository(data, Duration.ofDays(7), Duration.ofHours(24)),
                new PasswordHasher(new byte[32], 2), new PasswordPolicy(password -> false), TestMfa.service(data), false);
        StudyRepository studyRepository = new StudyRepository(data);
        llm = new StudyGeneratorTest.FakeLlm();
        // Runnable::run writes the top-up during the request that queued it
        StudyGenerator generator = new StudyGenerator(studyRepository, llm, id -> Optional.of("Plants."), Runnable::run);
        StudyController study = new StudyController(generator, studyRepository, auth, new QuizAttemptRepository(data));
        MissedQuestionController missed = new MissedQuestionController(new MissedQuestionRepository(data), auth);
        server = new ApiServer(routes -> {
            auth.register(routes);
            study.register(routes);
            missed.register(routes);
        });
        TestDatabase.addVideo(VIDEO, TestDatabase.topicId("Biology"));
        TestDatabase.exec("INSERT INTO video_study (youtube_id, summary, questions, model) VALUES (?, 'Plants make food.', CAST(? AS jsonb), 'test')",
                VIDEO, OLD_QUIZ);
    }

    @AfterEach
    void stop() {
        server.close();
    }

    private JsonNode answer(int question, int choice) {
        HttpResponse<String> response = server.send("POST", "/api/videos/" + VIDEO + "/study/answers",
                "{\"question\":" + question + ",\"choice\":" + choice + "}");
        assertEquals(200, response.statusCode(), response.body());
        return server.json(response);
    }

    private JsonNode study() {
        return server.json(server.get("/api/videos/" + VIDEO + "/study"));
    }

    @Test
    void anOldQuizIsServedThenToppedUpWithoutMovingItsQuestions() {
        server.send("POST", "/api/auth/register", REGISTER);
        assertFalse(answer(0, 2).get("correct").asBoolean());
        assertTrue(answer(1, 0).get("correct").asBoolean());

        // the first look still gets the old quiz; the top-up is written behind it
        assertEquals(2, study().get("questions").size());
        JsonNode questions = study().get("questions");
        assertEquals(StudyMaterial.MAX_QUESTIONS, questions.size());
        assertEquals("What do plants use?", questions.get(0).get("question").asText());
        assertEquals("Where does it happen?", questions.get(1).get("question").asText());
        assertEquals("Plants make food.", study().get("summary").asText());
        assertEquals(1, llm.prompts.size());
        assertEquals(StudyPrompt.QUIZ_VERSION, TestDatabase.number("SELECT quiz_version FROM video_study"));
        assertEquals(1, TestDatabase.number("SELECT count(*) FROM video_study WHERE topped_up_at IS NOT NULL"));

        // the points already earned stay, and old questions don't score again
        assertEquals(10, TestDatabase.number("SELECT sum(points) FROM quiz_attempts"));
        assertFalse(answer(1, 0).get("counted").asBoolean());
        // the new questions score once each, up to the last one (question 4)
        JsonNode last = answer(4, 0);
        assertTrue(last.get("counted").asBoolean());
        assertEquals(1, TestDatabase.number("SELECT count(*) FROM quiz_attempts WHERE question_index = 4"));

        // the miss on question 0 is still that same question, and retrying it still works (the
        // new options were shuffled, so the answer to question 4 may be a miss too)
        JsonNode missed = server.json(server.get("/api/me/missed-questions"));
        assertEquals(last.get("correct").asBoolean() ? 1 : 2, missed.get("total").asInt());
        JsonNode first = null;
        for (JsonNode question : missed.get("topics").get(0).get("questions")) {
            if (question.get("questionIndex").asInt() == 0) {
                first = question;
            }
        }
        assertEquals("What do plants use?", first.get("question").asText());
        HttpResponse<String> retry = server.send("POST", "/api/me/missed-questions/" + VIDEO + "/answers",
                "{\"question\":0,\"choice\":1}");
        assertTrue(server.json(retry).get("cleared").asBoolean());
    }

    @Test
    void aQuizRewrittenWhileTheModelWasWritingIsLeftAlone() {
        StudyRepository repository = new StudyRepository(TestDatabase.get());
        StudyMaterial old = repository.findOutdated(VIDEO).orElseThrow();
        // an admin's rewrite (or a ban) replaced the row meanwhile
        TestDatabase.exec("UPDATE video_study SET questions = jsonb_build_array(questions -> 0)");
        StudyMaterial topped = StudyParser.toppedUp(old, StudyParser.parse(StudyGeneratorTest.GOOD_REPLY).orElseThrow());
        assertFalse(repository.topUp(VIDEO, old, topped));
        assertEquals(1, TestDatabase.number("SELECT jsonb_array_length(questions) FROM video_study"));
    }
}
