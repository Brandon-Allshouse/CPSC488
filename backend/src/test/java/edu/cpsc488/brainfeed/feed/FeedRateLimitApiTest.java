package edu.cpsc488.brainfeed.feed;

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
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

// The rate limits on the feed, topic, interest, feedback and playlist endpoints, over real HTTP
// with the real database. Every request in a test comes from 127.0.0.1, so they all share one IP.
// The floods use requests the endpoint refuses (400 or 401) after counting them, which is quick
// and shows junk is counted too.
class FeedRateLimitApiTest {

    static final String REGISTER = "{\"email\":\"test@sru.edu\",\"username\":\"testuser\",\"password\":\"quiet lemon river walk\"}";
    static final String REGISTER_SECOND = "{\"email\":\"test2@sru.edu\",\"username\":\"testuser2\",\"password\":\"quiet lemon river walk\"}";

    ApiServer server;
    int math;

    @BeforeEach
    void setUp() {
        TestDatabase.reset();
        var data = TestDatabase.get();
        // breach check off: tests shouldn't call Have I Been Pwned
        AuthController auth = new AuthController(new UserRepository(data),
                new SessionRepository(data, Duration.ofDays(7), Duration.ofHours(24)),
                new PasswordHasher(new byte[32], 2), new PasswordPolicy(password -> false), TestMfa.service(data), false);
        FeedController feed = new FeedController(new TopicRepository(data), new VideoRepository(data), auth,
                topicIds -> false);
        PlaylistController playlists = new PlaylistController(new PlaylistRepository(data), auth);
        server = new ApiServer(routes -> {
            auth.register(routes);
            feed.register(routes);
            playlists.register(routes);
        });
        math = TestDatabase.topicId("Math");
        TestDatabase.addVideo("video000001", math);
    }

    @AfterEach
    void stop() {
        server.close();
    }

    /** Sends {@code count} requests at once and returns how many got each status. */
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
    void aLongBusySessionNeverHitsALimit() {
        server.send("POST", "/api/auth/register", REGISTER);
        assertEquals(200, server.get("/api/topics").statusCode());
        assertEquals(200, server.send("PUT", "/api/me/interests", "{\"topicIds\":[" + math + "]}").statusCode());
        assertEquals(200, server.get("/api/me/interests").statusCode());
        assertEquals(200, server.get("/api/me/video-feedback").statusCode());
        long watchLater = server.json(server.get("/api/me/playlists")).get("playlists").get(0).get("id").asLong();
        // Far more than one person does in a minute: 100 feed pages, a thumbs vote (or taking it
        // back) after every page, and saving to and unsaving from Watch later with a reload of the
        // playlists after each change, the way the Save menu does.
        for (int page = 0; page < 100; page++) {
            assertEquals(200, server.get("/api/feed?topics=" + math + "&seed=7&page=" + page).statusCode());
            assertEquals(204, (page % 2 == 0
                    ? server.send("PUT", "/api/me/video-feedback/video000001", "{\"feedback\":\"liked\"}")
                    : server.send("DELETE", "/api/me/video-feedback/video000001", null)).statusCode());
            String video = "/api/me/playlists/" + watchLater + "/videos/video000001";
            assertEquals(204, server.send(page % 2 == 0 ? "PUT" : "DELETE", video, null).statusCode());
            assertEquals(200, server.get("/api/me/playlists").statusCode());
        }
    }

    @Test
    void theFeedIsLimitedPerIp() throws Exception {
        // pages without topics are a 400, but still count
        int[] flood = burst(FeedController.FEED_PER_IP_PER_MINUTE + 50, () -> server.get("/api/feed"));
        ApiServer.assertGetBurstLimited(flood, 400, FeedController.FEED_PER_IP_PER_MINUTE,
                FeedController.FEED_PER_IP_PER_MINUTE + 50, "/api/feed");

        HttpResponse<String> refused = server.get("/api/feed?topics=" + math);
        assertEquals(429, refused.statusCode());
        assertEquals(FeedController.SLOW_DOWN, server.json(refused).get("error").asText());
        // the topic list is counted on its own, so it still loads
        assertEquals(200, server.get("/api/topics").statusCode());
    }

    @Test
    void topicsInterestsAndFeedbackListsAreLimitedPerIp() throws Exception {
        // a guest asking for someone's interests is a 401, but still counts
        int[] flood = burst(FeedController.READS_PER_IP_PER_MINUTE, () -> server.get("/api/me/interests"));
        ApiServer.assertGetBurstLimited(flood, 401, FeedController.READS_PER_IP_PER_MINUTE,
                FeedController.READS_PER_IP_PER_MINUTE, "/api/me/interests");

        assertEquals(429, server.get("/api/topics").statusCode());
        assertEquals(429, server.get("/api/me/video-feedback").statusCode());
        // the feed itself has its own count
        assertEquals(200, server.get("/api/feed?topics=" + math).statusCode());
    }

    @Test
    void votesAndInterestSavesAreLimitedPerAccount() throws Exception {
        server.send("POST", "/api/auth/register", REGISTER);
        int[] flood = burst(FeedController.WRITES_PER_USER_PER_MINUTE + 20,
                () -> server.send("PUT", "/api/me/video-feedback/not-an-id", "{\"feedback\":\"liked\"}"));
        assertEquals(FeedController.WRITES_PER_USER_PER_MINUTE, flood[400]);
        assertEquals(20, flood[429]);

        HttpResponse<String> refused = server.send("PUT", "/api/me/interests", "{\"topicIds\":[" + math + "]}");
        assertEquals(429, refused.statusCode());
        assertEquals(FeedController.SLOW_DOWN_CHANGES, server.json(refused).get("error").asText());
        assertEquals(429, server.send("DELETE", "/api/me/video-feedback/video000001", null).statusCode());

        // someone else on the same network can still vote: refused requests gave the IP its count back
        server.clearCookies();
        server.send("POST", "/api/auth/register", REGISTER_SECOND);
        assertEquals(204, server.send("PUT", "/api/me/video-feedback/video000001", "{\"feedback\":\"liked\"}").statusCode());
    }

    @Test
    void writesAreLimitedPerIpForGuestsToo() throws Exception {
        int[] flood = burst(FeedController.WRITES_PER_IP_PER_MINUTE,
                () -> server.send("PUT", "/api/me/video-feedback/video000001", "{\"feedback\":\"liked\"}"));
        assertEquals(FeedController.WRITES_PER_IP_PER_MINUTE, flood[401]);
        assertEquals(429, server.send("PUT", "/api/me/interests", "{\"topicIds\":[" + math + "]}").statusCode());
    }

    @Test
    void playlistChangesAreLimitedPerAccount() throws Exception {
        server.send("POST", "/api/auth/register", REGISTER);
        int[] flood = burst(FeedController.WRITES_PER_USER_PER_MINUTE + 20,
                () -> server.send("PUT", "/api/me/playlists/abc/videos/video000001", null));
        assertEquals(FeedController.WRITES_PER_USER_PER_MINUTE, flood[400]);
        assertEquals(20, flood[429]);

        HttpResponse<String> refused = server.send("POST", "/api/me/playlists", "{\"name\":\"Study\"}");
        assertEquals(429, refused.statusCode());
        assertEquals(FeedController.SLOW_DOWN_CHANGES, server.json(refused).get("error").asText());
        // the list still loads, and thumbs are counted separately
        assertEquals(200, server.get("/api/me/playlists").statusCode());
        assertNotEquals(429, server.send("PUT", "/api/me/video-feedback/video000001", "{\"feedback\":\"liked\"}").statusCode());
    }

    @Test
    void playlistListsAreLimitedPerIp() throws Exception {
        int[] flood = burst(FeedController.READS_PER_IP_PER_MINUTE, () -> server.get("/api/me/playlists"));
        ApiServer.assertGetBurstLimited(flood, 401, FeedController.READS_PER_IP_PER_MINUTE,
                FeedController.READS_PER_IP_PER_MINUTE, "/api/me/playlists");
        assertEquals(429, server.get("/api/me/playlists").statusCode());
    }
}
