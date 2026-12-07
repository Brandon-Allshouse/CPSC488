package edu.cpsc488.brainfeed;

import edu.cpsc488.brainfeed.auth.AuthController;
import edu.cpsc488.brainfeed.auth.PasswordHasher;
import edu.cpsc488.brainfeed.auth.PasswordPolicy;
import edu.cpsc488.brainfeed.auth.SessionRepository;
import edu.cpsc488.brainfeed.auth.TestMfa;
import edu.cpsc488.brainfeed.auth.UserRepository;
import edu.cpsc488.brainfeed.db.TestDatabase;
import edu.cpsc488.brainfeed.feed.FeedController;
import edu.cpsc488.brainfeed.history.WatchHistoryController;
import edu.cpsc488.brainfeed.history.WatchHistoryRepository;
import edu.cpsc488.brainfeed.learning.LearningProgressController;
import edu.cpsc488.brainfeed.learning.LearningProgressRepository;
import edu.cpsc488.brainfeed.learning.LearningProgressService;
import edu.cpsc488.brainfeed.progress.LeaderboardController;
import edu.cpsc488.brainfeed.progress.LeaderboardRepository;
import edu.cpsc488.brainfeed.review.MissedQuestionController;
import edu.cpsc488.brainfeed.review.MissedQuestionRepository;
import edu.cpsc488.brainfeed.saved.SavedVideoController;
import edu.cpsc488.brainfeed.saved.SavedVideoRepository;
import edu.cpsc488.brainfeed.saved.StudyNoteController;
import edu.cpsc488.brainfeed.saved.StudyNoteRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;

// The per-minute limits on the watch history, Study notebook, learning progress, missed-questions
// list, the feed's due review questions and the leaderboard setting, over real HTTP with the real
// database. Every request comes from 127.0.0.1, so they all share one IP. The floods use requests the endpoint refuses (400 or 401)
// after counting them, which is quick and shows junk is counted too.
class PersonalListsRateLimitApiTest {

    static final String REGISTER = "{\"email\":\"test@sru.edu\",\"username\":\"testuser\",\"password\":\"quiet lemon river walk\"}";
    static final String REGISTER_SECOND = "{\"email\":\"test2@sru.edu\",\"username\":\"testuser2\",\"password\":\"quiet lemon river walk\"}";

    // each GET with its own count
    static final List<String> LISTS = List.of(
            "/api/me/watch-history",
            "/api/me/saved-videos",
            "/api/me/study-notes",
            "/api/me/learning-progress",
            "/api/me/missed-questions",
            "/api/me/review/due",
            "/api/me/leaderboard-visibility");

    // [method, path with a bad video id, body]: one change per group, each refused with a 400
    static final List<String[]> CHANGES = List.of(
            new String[]{"PUT", "/api/me/watch-history/bad", null},
            new String[]{"POST", "/api/me/saved-videos/bad", null},
            new String[]{"PUT", "/api/me/study-notes/bad", "{\"note\":\"x\"}"},
            new String[]{"PUT", "/api/me/learning-progress/bad", "{\"status\":\"completed\"}"});

    ApiServer server;

    @BeforeEach
    void setUp() {
        TestDatabase.reset();
        var data = TestDatabase.get();
        AuthController auth = new AuthController(new UserRepository(data),
                new SessionRepository(data, Duration.ofDays(7), Duration.ofHours(24)),
                new PasswordHasher(new byte[32], 2), new PasswordPolicy(password -> false), TestMfa.service(data), false);
        server = new ApiServer(routes -> {
            auth.register(routes);
            new WatchHistoryController(new WatchHistoryRepository(data, WatchHistoryController.LIMIT), auth).register(routes);
            new SavedVideoController(new SavedVideoRepository(data), auth).register(routes);
            new StudyNoteController(new StudyNoteRepository(data), auth).register(routes);
            new LearningProgressController(
                    new LearningProgressService(new LearningProgressRepository(data)), auth).register(routes);
            new MissedQuestionController(new MissedQuestionRepository(data), auth).register(routes);
            new LeaderboardController(new LeaderboardRepository(data), auth).register(routes);
        });
        TestDatabase.addVideo("video000001", TestDatabase.topicId("Math"));
    }

    @AfterEach
    void stop() {
        server.close();
    }

    /**
     * Sends {@code count} requests from 16 threads at once and counts the replies by status code
     * (index = status), so a limit is tested under real parallel load.
     */
    static int[] burst(int count, Supplier<HttpResponse<String>> request) throws Exception {
        List<Callable<Integer>> calls = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            calls.add(() -> request.get().statusCode());
        }
        int[] byStatus = new int[600];
        try (ExecutorService pool = Executors.newFixedThreadPool(16)) {
            for (Future<Integer> status : pool.invokeAll(calls)) {
                byStatus[status.get()]++;
            }
        }
        return byStatus;
    }

    @Test
    void aBusySessionNeverHitsALimit() {
        server.send("POST", "/api/auth/register", REGISTER);
        // far more than anyone does in a minute: play, save, note, progress and reload, 100 times
        for (int i = 0; i < 100; i++) {
            assertEquals(204, server.send("PUT", "/api/me/watch-history/video000001", null).statusCode());
            assertEquals(204, server.send("POST", "/api/me/saved-videos/video000001", null).statusCode());
            assertEquals(200, server.send("PUT", "/api/me/study-notes/video000001", "{\"note\":\"n" + i + "\"}").statusCode());
            assertEquals(204, server.send("PUT", "/api/me/learning-progress/video000001",
                    "{\"status\":\"in_progress\"}").statusCode());
            for (String list : LISTS) {
                assertEquals(200, server.get(list).statusCode(), list);
            }
        }
    }

    @Test
    void eachListIsLimitedPerIpOnItsOwn() throws Exception {
        for (int i = 0; i < LISTS.size(); i++) {
            String list = LISTS.get(i);
            // A guest asking is a 401, but still counts. Each earlier round already asked once (below).
            int left = FeedController.READS_PER_IP_PER_MINUTE - i;
            int[] flood = burst(left, () -> server.get(list));
            ApiServer.assertGetBurstLimited(flood, 401, left, left, list);
            HttpResponse<String> refused = server.get(list);
            assertEquals(429, refused.statusCode(), list);
            assertEquals(FeedController.SLOW_DOWN, server.json(refused).get("error").asText());
            // the lists not flooded yet still answer
            for (String other : LISTS.subList(i + 1, LISTS.size())) {
                assertEquals(401, server.get(other).statusCode(), other);
            }
        }
        // the learning progress export shares its list's count
        assertEquals(429, server.get("/api/me/learning-progress/export").statusCode());
    }

    @Test
    void changesAreLimitedPerAccount() throws Exception {
        server.send("POST", "/api/auth/register", REGISTER);
        for (String[] change : CHANGES) {
            int[] flood = burst(FeedController.WRITES_PER_USER_PER_MINUTE + 10,
                    () -> server.send(change[0], change[1], change[2]));
            assertEquals(FeedController.WRITES_PER_USER_PER_MINUTE, flood[400], change[1]);
            assertEquals(10, flood[429], change[1]);
            HttpResponse<String> refused = server.send(change[0], change[1].replace("bad", "video000001"), change[2]);
            assertEquals(429, refused.statusCode(), change[1]);
            assertEquals(FeedController.SLOW_DOWN_CHANGES, server.json(refused).get("error").asText());
        }
        // someone else on the same network still gets through: refused requests gave the IP its count back
        server.clearCookies();
        server.send("POST", "/api/auth/register", REGISTER_SECOND);
        assertEquals(204, server.send("PUT", "/api/me/watch-history/video000001", null).statusCode());
        assertEquals(204, server.send("POST", "/api/me/saved-videos/video000001", null).statusCode());
        assertEquals(200, server.send("PUT", "/api/me/study-notes/video000001", "{\"note\":\"x\"}").statusCode());
        assertEquals(204, server.send("PUT", "/api/me/learning-progress/video000001", "{\"status\":\"planned\"}").statusCode());
    }

    @Test
    void changesAreLimitedPerIpForGuestsToo() throws Exception {
        int[] flood = burst(FeedController.WRITES_PER_IP_PER_MINUTE,
                () -> server.send("DELETE", "/api/me/watch-history", null));
        assertEquals(FeedController.WRITES_PER_IP_PER_MINUTE, flood[401]);
        assertEquals(429, server.send("DELETE", "/api/me/watch-history/video000001", null).statusCode());
        // the notebook has its own count
        assertEquals(401, server.send("DELETE", "/api/me/saved-videos/video000001", null).statusCode());
    }
}
