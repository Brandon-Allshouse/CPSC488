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
import edu.cpsc488.brainfeed.feed.FeedController;
import edu.cpsc488.brainfeed.feed.TopicRepository;
import edu.cpsc488.brainfeed.feed.VideoRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

import static edu.cpsc488.brainfeed.mastery.MasteryTestData.answer;
import static edu.cpsc488.brainfeed.mastery.MasteryTestData.quizVideo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

// The feed wired to the real mastery boosts like App.java, over HTTP: which cards are brought
// forward and say why, and that answering quizzes mid-scroll doesn't move the pages still to come.
class MasteryFeedApiTest {

    static final String REGISTER = "{\"email\":\"test@sru.edu\",\"username\":\"testuser\",\"password\":\"quiet lemon river walk\"}";

    ApiServer server;
    int math;
    long me;

    @BeforeEach
    void setUp() {
        TestDatabase.reset();
        var data = TestDatabase.get();
        AuthController auth = new AuthController(new UserRepository(data),
                new SessionRepository(data, Duration.ofDays(7), Duration.ofHours(24)),
                new PasswordHasher(new byte[32], 2), new PasswordPolicy(password -> false), TestMfa.service(data), false);
        FeedController feed = new FeedController(new TopicRepository(data), new VideoRepository(data), auth,
                topicIds -> false, (ids, ip) -> { }, new MasteryRepository(data)::feedBoosts);
        server = new ApiServer(routes -> {
            auth.register(routes);
            feed.register(routes);
        });
        math = TestDatabase.topicId("Math");
        server.send("POST", "/api/auth/register", REGISTER);
        me = TestDatabase.number("SELECT id FROM users WHERE username = 'testuser'");

        // Algebra 2: all three right answers in one video, so its checkpoint waits for answers in
        // another video. Four more Algebra 2 videos to bring forward, and 40 Calculus ones.
        quizVideo("video000001", "Algebra 2");
        answer(me, "video000001", 0, true, 30);
        answer(me, "video000001", 1, true, 29);
        answer(me, "video000001", 2, true, 28);
        for (int i = 2; i <= 5; i++) {
            TestDatabase.addVideo("video00000" + i, TestDatabase.topicId("Algebra 2"));
        }
        TestDatabase.exec("INSERT INTO videos (youtube_id, topic_id, title, channel_title, published_at) "
                + "SELECT 'calc' || lpad(g::text, 7, '0'), ?, 'Calculus', 'Calc Channel', now() FROM generate_series(1, 40) g",
                TestDatabase.topicId("Calculus"));
    }

    @AfterEach
    void stop() {
        server.close();
    }

    private JsonNode page(int page, long seed, Long asOf) {
        String path = "/api/feed?topics=" + math + "&seed=" + seed + "&page=" + page + (asOf == null ? "" : "&asOf=" + asOf);
        HttpResponse<String> response = server.get(path);
        assertEquals(200, response.statusCode(), response.body());
        return server.json(response);
    }

    /** Every page from {@code first} on, all with the same asOf. */
    private List<JsonNode> rest(int first, long seed, long asOf) {
        List<JsonNode> videos = new ArrayList<>();
        for (int p = first; p < 10; p++) {
            JsonNode body = page(p, seed, asOf);
            body.get("videos").forEach(videos::add);
            if (body.get("nextPage").isNull()) {
                break;
            }
        }
        return videos;
    }

    @Test
    void unansweredVideosOfTheWaitingTopicSayWhyTheyCameUp() {
        int labelled = 0;
        for (long seed = 1; seed <= 10; seed++) {
            JsonNode first = page(0, seed, null);
            List<JsonNode> all = new ArrayList<>();
            first.get("videos").forEach(all::add);
            all.addAll(rest(1, seed, first.get("asOf").asLong()));
            assertEquals(45, all.size());
            for (JsonNode video : all) {
                if (!video.get("boost").isNull()) {
                    labelled++;
                    assertEquals("Toward level 2", video.get("boost").asText());
                    // the video already answered isn't what the checkpoint is waiting for
                    assertFalse(video.get("youtubeId").asText().equals("video000001"));
                    assertEquals(TestDatabase.topicId("Algebra 2"), video.get("topicId").asInt());
                }
            }
        }
        assertTrue(labelled > 0);
    }

    @Test
    void answeringWhileScrollingDoesntMoveThePagesStillToCome() {
        long seed = 77;
        JsonNode first = page(0, seed, null);
        long asOf = first.get("asOf").asLong();
        List<String> shown = new ArrayList<>();
        first.get("videos").forEach(v -> shown.add(v.get("youtubeId").asText()));
        List<String> expected = new ArrayList<>(shown);
        rest(1, seed, asOf).forEach(v -> expected.add(v.get("youtubeId").asText()));

        // a quiz answered in a second Algebra 2 video unlocks the checkpoint, which ends the boost
        TestDatabase.exec("INSERT INTO video_study (youtube_id, summary, questions, model) "
                + "SELECT 'video000002', summary, questions, model FROM video_study WHERE youtube_id = 'video000001'");
        answer(me, "video000002", 0, true, 0);
        answer(me, "video000002", 1, true, 0);

        rest(1, seed, asOf).forEach(v -> shown.add(v.get("youtubeId").asText()));
        assertEquals(expected, shown);
        assertEquals(45, new HashSet<>(shown).size());
        // a new visit sees the new state: nothing is waiting for videos any more
        page(0, seed, null).get("videos").forEach(v -> assertTrue(v.get("boost").isNull()));
    }

    @Test
    void guestsGetThePlainFeed() {
        server.clearCookies();
        JsonNode body = page(0, 5, null);
        assertTrue(body.get("asOf").isNull());
        body.get("videos").forEach(v -> assertTrue(v.get("boost").isNull()));
    }
}
