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
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

// The feed, interests and feedback endpoints over real HTTP, so bad input is checked to be a 400
// (never a 500) all the way through, not just in the helper methods.
class FeedApiTest {

    static final String REGISTER = "{\"email\":\"test@sru.edu\",\"username\":\"testuser\",\"password\":\"quiet lemon river walk\"}";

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
        server = new ApiServer(routes -> {
            auth.register(routes);
            feed.register(routes);
        });
        math = TestDatabase.topicId("Math");
        TestDatabase.addVideo("video000001", math);
        server.send("POST", "/api/auth/register", REGISTER);
    }

    @AfterEach
    void stop() {
        server.close();
    }

    @Test
    void savingAndReadingInterests() {
        HttpResponse<String> saved = server.send("PUT", "/api/me/interests", "{\"topicIds\":[" + math + "," + math + "]}");
        assertEquals(200, saved.statusCode());
        assertEquals("[" + math + "]", server.json(saved).get("topicIds").toString());
        assertEquals("[" + math + "]", server.json(server.get("/api/me/interests")).get("topicIds").toString());
    }

    @Test
    void badInterestsAre400() {
        assertEquals(400, server.send("PUT", "/api/me/interests", "{\"topicIds\":[999999]}").statusCode());
        assertEquals(400, server.send("PUT", "/api/me/interests", "{\"topicIds\":[]}").statusCode());
        assertEquals(400, server.send("PUT", "/api/me/interests", "{\"topicIds\":[null]}").statusCode());
        assertEquals(400, server.send("PUT", "/api/me/interests", "{\"topicIds\":\"math\"}").statusCode());
        assertEquals(400, server.send("PUT", "/api/me/interests", "{\"topicIds\":[99999999999]}").statusCode());
        // a user id in the body is refused, not used
        assertEquals(400, server.send("PUT", "/api/me/interests", "{\"topicIds\":[" + math + "],\"userId\":1}").statusCode());
    }

    @Test
    void theFeedServesVideosAndRejectsBadQueries() {
        HttpResponse<String> page = server.get("/api/feed?topics=" + math + "&seed=7&page=0");
        assertEquals(200, page.statusCode());
        assertEquals("video000001", server.json(page).get("videos").get(0).get("youtubeId").asText());
        assertEquals(400, server.get("/api/feed").statusCode());
        assertEquals(400, server.get("/api/feed?topics=abc").statusCode());
        assertEquals(400, server.get("/api/feed?topics=" + math + "&page=-1").statusCode());
        assertEquals(400, server.get("/api/feed?topics=999999").statusCode());
    }

    @Test
    void theLengthFilterIsAppliedAndAnythingElseIs400() {
        TestDatabase.exec("UPDATE videos SET duration_seconds = 45 WHERE youtube_id = 'video000001'");
        TestDatabase.addVideo("video000002", math);
        TestDatabase.exec("UPDATE videos SET duration_seconds = 900 WHERE youtube_id = 'video000002'");
        String feed = "/api/feed?topics=" + math + "&seed=7&page=0";
        assertEquals("[\"video000001\"]", idsOf(server.get(feed + "&length=short")));
        assertEquals("[\"video000002\"]", idsOf(server.get(feed + "&length=long")));
        assertEquals(2, server.json(server.get(feed + "&length=any")).get("videos").size());
        assertEquals(2, server.json(server.get(feed)).get("videos").size());
        HttpResponse<String> bad = server.get(feed + "&length=Shorts");
        assertEquals(400, bad.statusCode());
        assertEquals(VideoLength.INVALID, server.json(bad).get("error").asText());
        assertEquals(400, server.get(feed + "&length=%27%3B--").statusCode());
    }

    // The page's video ids as a JSON array, in order.
    private String idsOf(HttpResponse<String> page) {
        assertEquals(200, page.statusCode());
        List<String> ids = new java.util.ArrayList<>();
        server.json(page).get("videos").forEach(v -> ids.add("\"" + v.get("youtubeId").asText() + "\""));
        return "[" + String.join(",", ids) + "]";
    }

    @Test
    void likingAndUnliking() {
        assertEquals(204, server.send("PUT", "/api/me/video-feedback/video000001", "{\"feedback\":\"liked\"}").statusCode());
        HttpResponse<String> lists = server.get("/api/me/video-feedback");
        assertEquals("video000001", server.json(lists).get("likedVideos").get(0).get("youtubeId").asText());
        assertEquals(204, server.send("DELETE", "/api/me/video-feedback/video000001", null).statusCode());
        assertEquals(0, server.json(server.get("/api/me/video-feedback")).get("likedVideos").size());
    }

    @Test
    void badFeedbackIs400() {
        assertEquals(400, server.send("PUT", "/api/me/video-feedback/video000001", "{\"feedback\":\"love\"}").statusCode());
        assertEquals(400, server.send("PUT", "/api/me/video-feedback/not-an-id", "{\"feedback\":\"liked\"}").statusCode());
        assertEquals(400, server.send("PUT", "/api/me/video-feedback/video000001", "{}").statusCode());
        // a video we don't have can't be liked
        HttpResponse<String> unknown = server.send("PUT", "/api/me/video-feedback/video000009", "{\"feedback\":\"liked\"}");
        assertEquals(400, unknown.statusCode());
        assertFalse(unknown.body().contains("SQL"));
    }

    @Test
    void aNewVotePastTheCapIs409WithAMessage() {
        long user = TestDatabase.number("SELECT id FROM users WHERE username = 'testuser'");
        TestDatabase.exec("""
                INSERT INTO videos (youtube_id, topic_id, title, channel_title, published_at)
                SELECT 'many' || lpad(g::text, 7, '0'), ?, 'Video', 'Test Channel', now() FROM generate_series(1, ?) g""",
                math, VideoRepository.MAX_VOTES);
        TestDatabase.exec("INSERT INTO user_video_feedback (user_id, youtube_id, feedback) "
                + "SELECT ?, youtube_id, 'liked' FROM videos WHERE youtube_id LIKE 'many%'", user);

        HttpResponse<String> full = server.send("PUT", "/api/me/video-feedback/video000001", "{\"feedback\":\"liked\"}");
        assertEquals(409, full.statusCode());
        assertEquals("You can have at most 1000 likes and dislikes. Clear some in Your videos first.",
                server.json(full).get("error").asText());
    }

    // The video ids on the first math feed page, with a fixed seed so runs compare.
    private List<String> feedIds() {
        List<String> ids = new ArrayList<>();
        server.json(server.get("/api/feed?topics=" + math + "&seed=7&page=0")).get("videos")
                .forEach(v -> ids.add(v.get("youtubeId").asText()));
        return ids;
    }

    @Test
    void aDislikedVideoLeavesTheFeedAndComesBackWhenCleared() {
        TestDatabase.addVideo("video000002", math);
        assertEquals(204, server.send("PUT", "/api/me/video-feedback/video000001", "{\"feedback\":\"disliked\"}").statusCode());
        assertEquals(List.of("video000002"), feedIds());
        server.send("DELETE", "/api/me/video-feedback/video000001", null);
        assertEquals(2, feedIds().size());
    }

    @Test
    void aGuestsDislikesComeFromTheQueryString() {
        TestDatabase.addVideo("video000002", math);
        server.clearCookies();
        HttpResponse<String> page = server.get("/api/feed?topics=" + math + "&seed=7&page=0&disliked=video000001&liked=video000002");
        assertEquals(200, page.statusCode());
        assertEquals(1, server.json(page).get("videos").size());
        assertEquals("video000002", server.json(page).get("videos").get(0).get("youtubeId").asText());
    }

    @Test
    void aSignedInUserCantUseGuestVotes() {
        // the session decides whose votes count, so the query string is ignored
        HttpResponse<String> page = server.get("/api/feed?topics=" + math + "&seed=7&page=0&disliked=video000001");
        assertEquals(200, page.statusCode());
        assertEquals(1, server.json(page).get("videos").size());
    }

    @Test
    void badGuestVotesAre400() {
        server.clearCookies();
        String feed = "/api/feed?topics=" + math + "&seed=7&page=0";
        assertEquals(400, server.get(feed + "&disliked=not-an-id").statusCode());
        assertEquals(400, server.get(feed + "&liked=video000001,%27%3B--").statusCode());
        String tooMany = String.join(",", Collections.nCopies(FeedController.MAX_GUEST_VOTES + 1, "video000001"));
        HttpResponse<String> refused = server.get(feed + "&disliked=" + tooMany);
        assertEquals(400, refused.statusCode());
        assertFalse(refused.body().contains("SQL"));
        assertEquals(400, server.get(feed + "&liked=" + tooMany).statusCode());
    }

    @Test
    void aSignedInFeedSaysWhenItsBoostsAreFromAndAGuestsDoesnt() {
        long before = System.currentTimeMillis();
        HttpResponse<String> first = server.get("/api/feed?topics=" + math + "&seed=7&page=0");
        assertEquals(200, first.statusCode());
        long asOf = server.json(first).get("asOf").asLong();
        assertTrue(asOf >= before && asOf <= System.currentTimeMillis());
        // a video that wasn't brought forward says so with null
        assertTrue(server.json(first).get("videos").get(0).get("boost").isNull());
        // sent back, it's kept
        HttpResponse<String> next = server.get("/api/feed?topics=" + math + "&seed=7&page=0&asOf=" + asOf);
        assertEquals(asOf, server.json(next).get("asOf").asLong());

        server.clearCookies();
        HttpResponse<String> guest = server.get("/api/feed?topics=" + math + "&seed=7&page=0&asOf=" + asOf);
        assertEquals(200, guest.statusCode());
        assertTrue(server.json(guest).get("asOf").isNull());
    }

    @Test
    void aBadAsOfIs400AndAnOldOneIsReplaced() {
        String feed = "/api/feed?topics=" + math + "&seed=7&page=0";
        HttpResponse<String> bad = server.get(feed + "&asOf=yesterday");
        assertEquals(400, bad.statusCode());
        assertEquals("asOf must be a whole number.", server.json(bad).get("error").asText());
        assertEquals(400, server.get(feed + "&asOf=1.5").statusCode());
        HttpResponse<String> old = server.get(feed + "&asOf=1000");
        assertEquals(200, old.statusCode());
        assertTrue(server.json(old).get("asOf").asLong() > 1000);
    }
}
