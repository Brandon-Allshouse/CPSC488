package edu.cpsc488.brainfeed.feed;

import edu.cpsc488.brainfeed.ApiServer;
import edu.cpsc488.brainfeed.auth.AuthController;
import edu.cpsc488.brainfeed.auth.PasswordHasher;
import edu.cpsc488.brainfeed.auth.PasswordPolicy;
import edu.cpsc488.brainfeed.auth.SessionRepository;
import edu.cpsc488.brainfeed.auth.TestMfa;
import edu.cpsc488.brainfeed.auth.UserRepository;
import edu.cpsc488.brainfeed.db.TestDatabase;
import edu.cpsc488.brainfeed.history.WatchHistoryController;
import edu.cpsc488.brainfeed.history.WatchHistoryRepository;
import edu.cpsc488.brainfeed.learning.LearningProgressController;
import edu.cpsc488.brainfeed.learning.LearningProgressRepository;
import edu.cpsc488.brainfeed.learning.LearningProgressService;
import edu.cpsc488.brainfeed.progress.LeaderboardController;
import edu.cpsc488.brainfeed.progress.LeaderboardRepository;
import edu.cpsc488.brainfeed.progress.QuizAttemptRepository;
import edu.cpsc488.brainfeed.reading.ReadingController;
import edu.cpsc488.brainfeed.reading.ReadingRepository;
import edu.cpsc488.brainfeed.review.MissedQuestionController;
import edu.cpsc488.brainfeed.review.MissedQuestionRepository;
import edu.cpsc488.brainfeed.saved.SavedVideoController;
import edu.cpsc488.brainfeed.saved.SavedVideoRepository;
import edu.cpsc488.brainfeed.saved.StudyNoteController;
import edu.cpsc488.brainfeed.saved.StudyNoteRepository;
import edu.cpsc488.brainfeed.study.QuizReportController;
import edu.cpsc488.brainfeed.study.QuizReportRepository;
import edu.cpsc488.brainfeed.study.StudyController;
import edu.cpsc488.brainfeed.study.StudyGenerator;
import edu.cpsc488.brainfeed.study.StudyRepository;
import edu.cpsc488.brainfeed.topics.AiTopicRepository;
import edu.cpsc488.brainfeed.topics.TopicFinder;
import edu.cpsc488.brainfeed.topics.TopicFinderController;
import edu.cpsc488.brainfeed.topics.TopicReviewer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.URLEncoder;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

// Letters and other junk in number fields, sent over real HTTP to every route that takes a number
// (query strings, path ids and JSON fields). Each must be a 400 with a plain message, never a 500.
class NumberInputApiTest {

    static final String REGISTER = "{\"email\":\"test@sru.edu\",\"username\":\"testuser\",\"password\":\"quiet lemon river walk\"}";
    // What people type into a number field by mistake, plus what a tampered request might send.
    static final List<String> NOT_WHOLE_NUMBERS = List.of("abc", "1.5", "1e3", "NaN", "Infinity", "0x10", "1 2",
            "99999999999999999999", "--1", "½");
    // The same as JSON values: strings, decimals, booleans, null, lists and numbers too big for an int.
    static final List<String> BAD_JSON_NUMBERS = List.of("\"abc\"", "\"1\"", "\"\"", "1.5", "1.0", "-1", "true",
            "null", "[1]", "{}", "99999999999999999999", "1e0");
    static final String SERVER_ERROR = "Something went wrong on our end.";

    ApiServer server;
    int math;

    @BeforeEach
    void setUp() {
        TestDatabase.reset();
        var data = TestDatabase.get();
        AuthController auth = new AuthController(new UserRepository(data),
                new SessionRepository(data, Duration.ofDays(7), Duration.ofHours(24)),
                new PasswordHasher(new byte[32], 2), new PasswordPolicy(password -> false), TestMfa.service(data), false);
        // no model: the study routes still check their input, they just never write anything new
        StudyRepository studies = new StudyRepository(data);
        StudyGenerator generator = new StudyGenerator(studies, null, id -> Optional.empty(), Runnable::run);
        AiTopicRepository aiTopics = new AiTopicRepository(data);
        server = new ApiServer(routes -> {
            auth.register(routes);
            new FeedController(new TopicRepository(data), new VideoRepository(data), auth, ids -> false).register(routes);
            new PlaylistController(new PlaylistRepository(data), auth).register(routes);
            new ReadingController(new ReadingRepository(data)).register(routes);
            new StudyController(generator, studies, auth, new QuizAttemptRepository(data)).register(routes);
            new QuizReportController(new QuizReportRepository(data), auth).register(routes);
            new MissedQuestionController(new MissedQuestionRepository(data), auth).register(routes);
            new LeaderboardController(new LeaderboardRepository(data), auth).register(routes);
            new SavedVideoController(new SavedVideoRepository(data), auth).register(routes);
            new StudyNoteController(new StudyNoteRepository(data), auth).register(routes);
            new LearningProgressController(
                    new LearningProgressService(new LearningProgressRepository(data)), auth).register(routes);
            new WatchHistoryController(new WatchHistoryRepository(data, WatchHistoryController.LIMIT), auth).register(routes);
            new TopicFinderController(new TopicFinder(aiTopics), new TopicReviewer(aiTopics, null, Runnable::run),
                    ids -> false, auth).register(routes);
        });
        math = TestDatabase.topicId("Math");
        TestDatabase.addVideo("video000001", math);
        server.send("POST", "/api/auth/register", REGISTER);
    }

    @AfterEach
    void stop() {
        server.close();
    }

    /** A 400 with a readable message, never the generic 500 one. */
    private String assertClean400(HttpResponse<String> response, String what) {
        assertEquals(400, response.statusCode(), what + " -> " + response.body());
        String error = server.json(response).get("error").asText();
        assertFalse(error.isBlank(), what);
        assertFalse(error.equals(SERVER_ERROR), what);
        return error;
    }

    private static String q(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    @Test
    void feedPageSeedAndTopicsMustBeWholeNumbers() {
        for (String bad : NOT_WHOLE_NUMBERS) {
            assertEquals("Page must be a whole number from 0 to " + FeedController.MAX_PAGE + ".",
                    assertClean400(server.get("/api/feed?topics=" + math + "&page=" + q(bad)), "page=" + bad));
            assertEquals("Seed must be a whole number.",
                    assertClean400(server.get("/api/feed?topics=" + math + "&seed=" + q(bad)), "seed=" + bad));
            assertEquals("Topic ids must be whole numbers.",
                    assertClean400(server.get("/api/feed?topics=" + q(bad)), "topics=" + bad));
        }
        assertClean400(server.get("/api/feed?topics=" + math + "&page=-1"), "page=-1");
        assertClean400(server.get("/api/feed?topics=" + math + "&page=" + (FeedController.MAX_PAGE + 1)), "page too big");
        assertClean400(server.get("/api/feed?topics=" + math + ",,"), "empty topic id");
        assertEquals("Pick at least one topic.", assertClean400(server.get("/api/feed?topics="), "no topics"));
        // a whole number that isn't a topic is still a clean 400
        assertEquals("Unknown topic.", assertClean400(server.get("/api/feed?topics=-1"), "topics=-1"));
        // left blank means the default, like leaving it out
        assertEquals(200, server.get("/api/feed?topics=" + math + "&page=&seed=").statusCode());
    }

    @Test
    void quickReadsTopicsAndSeedMustBeWholeNumbers() {
        for (String bad : NOT_WHOLE_NUMBERS) {
            assertEquals("Seed must be a whole number.",
                    assertClean400(server.get("/api/readings?topics=" + math + "&seed=" + q(bad)), "seed=" + bad));
            assertEquals("Topic ids must be whole numbers.",
                    assertClean400(server.get("/api/readings?topics=" + q(bad)), "topics=" + bad));
        }
        assertEquals(200, server.get("/api/readings?topics=" + math + "&seed=-5").statusCode());
    }

    @Test
    void savedInterestsMustBeRealWholeNumbers() {
        for (String bad : BAD_JSON_NUMBERS) {
            assertClean400(server.send("PUT", "/api/me/interests", "{\"topicIds\":[" + bad + "]}"), "topicIds=[" + bad + "]");
        }
        // Jackson would otherwise have turned these into the number 1 and the topic id
        assertEquals("Topic ids must be whole numbers.",
                assertClean400(server.send("PUT", "/api/me/interests", "{\"topicIds\":[" + math + ".5]}"), "decimal"));
        assertEquals("Topic ids must be whole numbers.",
                assertClean400(server.send("PUT", "/api/me/interests", "{\"topicIds\":[\"" + math + "\"]}"), "string"));
        assertClean400(server.send("PUT", "/api/me/interests", "{\"topicIds\":" + math + "}"), "not a list");
        assertClean400(server.send("PUT", "/api/me/interests", "{\"topicIds\":[NaN]}"), "NaN");
        assertClean400(server.send("PUT", "/api/me/interests", "{\"topicIds\":[-1]}"), "negative");
        assertEquals(200, server.send("PUT", "/api/me/interests", "{\"topicIds\":[" + math + "]}").statusCode());
    }

    @Test
    void playlistIdsInTheUrlMustBePositiveWholeNumbers() {
        for (String bad : List.of("abc", "1.5", "0", "-1", "99999999999999999999", "NaN", "1e3", "%20", "%2B1")) {
            assertEquals("Invalid playlist id.",
                    assertClean400(server.send("DELETE", "/api/me/playlists/" + bad, null), "delete " + bad));
            assertClean400(server.send("PUT", "/api/me/playlists/" + bad + "/videos/video000001", null), "add " + bad);
            assertClean400(server.send("DELETE", "/api/me/playlists/" + bad + "/videos/video000001", null), "remove " + bad);
        }
    }

    @Test
    void quizAnswersMustBeWholeNumbersInRange() {
        for (String bad : BAD_JSON_NUMBERS) {
            String error = assertClean400(server.send("POST", "/api/videos/video000001/study/answers",
                    "{\"question\":" + bad + ",\"choice\":0}"), "question=" + bad);
            assertEquals("Question must be a whole number from 0 to 2.", error);
            assertClean400(server.send("POST", "/api/videos/video000001/study/answers",
                    "{\"question\":0,\"choice\":" + bad + "}"), "choice=" + bad);
        }
        assertClean400(server.send("POST", "/api/videos/video000001/study/answers", "{\"question\":0,\"choice\":4}"), "choice=4");
        assertClean400(server.send("POST", "/api/videos/video000001/study/answers", "{\"question\":NaN,\"choice\":0}"), "NaN");
    }

    @Test
    void reviewRetriesMustBeWholeNumbersInRange() {
        for (String bad : BAD_JSON_NUMBERS) {
            assertEquals("Choice must be a whole number from 0 to 3.",
                    assertClean400(server.send("POST", "/api/me/missed-questions/video000001/answers",
                            "{\"question\":0,\"choice\":" + bad + "}"), "choice=" + bad));
            assertClean400(server.send("POST", "/api/me/missed-questions/video000001/answers",
                    "{\"question\":" + bad + ",\"choice\":0}"), "question=" + bad);
        }
    }

    @Test
    void videoIdsInTheUrlAreCheckedOnEveryRoute() {
        for (String bad : List.of("abc", "12345", "99999999999999999999", "video00000!")) {
            String id = q(bad);
            assertClean400(server.get("/api/videos/" + id + "/study"), "study " + bad);
            assertClean400(server.send("POST", "/api/videos/" + id + "/study/answers", "{\"question\":0,\"choice\":0}"), bad);
            assertClean400(server.send("PUT", "/api/me/quiz-reports/" + id, "{\"reason\":\"other\"}"), "report " + bad);
            assertClean400(server.send("POST", "/api/me/missed-questions/" + id + "/answers", "{\"question\":0,\"choice\":0}"), bad);
            assertClean400(server.send("PUT", "/api/me/video-feedback/" + id, "{\"feedback\":\"liked\"}"), "vote " + bad);
            assertClean400(server.send("POST", "/api/me/saved-videos/" + id, null), "save " + bad);
            assertClean400(server.send("PUT", "/api/me/study-notes/" + id, "{\"note\":\"x\"}"), "note " + bad);
            assertClean400(server.send("PUT", "/api/me/learning-progress/" + id, "{\"status\":\"planned\"}"), bad);
            assertClean400(server.send("PUT", "/api/me/watch-history/" + id, null), "history " + bad);
        }
    }

    @Test
    void textAndTrueFalseFieldsRefuseNumbersAndViceVersa() {
        assertClean400(server.send("PUT", "/api/me/leaderboard-visibility", "{\"showOnLeaderboard\":1}"), "1 for a boolean");
        assertClean400(server.send("PUT", "/api/me/leaderboard-visibility", "{\"showOnLeaderboard\":\"abc\"}"), "abc");
        assertEquals("asTyped must be true or false.", assertClean400(server.send("POST", "/api/me/topics",
                "{\"name\":\"Black Holes\",\"asTyped\":\"true\"}"), "asTyped as text"));
        assertClean400(server.send("POST", "/api/me/topics", "{\"name\":\"Black Holes\",\"asTyped\":1}"), "asTyped=1");
        assertClean400(server.send("POST", "/api/me/topics", "{\"name\":12345}"), "a number for a topic name");
        assertClean400(server.send("PUT", "/api/me/learning-progress/video000001", "{\"status\":1}"), "status=1");
        assertClean400(server.send("PUT", "/api/me/study-notes/video000001", "{\"note\":123}"), "note=123");
        assertClean400(server.send("PUT", "/api/me/quiz-reports/video000001", "{\"reason\":1}"), "reason=1");
        assertClean400(server.send("PUT", "/api/me/video-feedback/video000001", "{\"feedback\":1}"), "feedback=1");
    }
}
