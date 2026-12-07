package edu.cpsc488.brainfeed;

import edu.cpsc488.brainfeed.admin.AdminController;
import edu.cpsc488.brainfeed.admin.AdminRepository;
import edu.cpsc488.brainfeed.auth.AuthController;
import edu.cpsc488.brainfeed.auth.Mfa;
import edu.cpsc488.brainfeed.auth.MfaController;
import edu.cpsc488.brainfeed.auth.PasswordHasher;
import edu.cpsc488.brainfeed.auth.PasswordPolicy;
import edu.cpsc488.brainfeed.auth.SessionRepository;
import edu.cpsc488.brainfeed.auth.TestMfa;
import edu.cpsc488.brainfeed.auth.UserRepository;
import edu.cpsc488.brainfeed.db.TestDatabase;
import edu.cpsc488.brainfeed.export.ExportController;
import edu.cpsc488.brainfeed.feed.FeedController;
import edu.cpsc488.brainfeed.feed.PlaylistController;
import edu.cpsc488.brainfeed.feed.PlaylistRepository;
import edu.cpsc488.brainfeed.feed.TopicRepository;
import edu.cpsc488.brainfeed.feed.VideoRepository;
import edu.cpsc488.brainfeed.flashcards.DeckController;
import edu.cpsc488.brainfeed.flashcards.DeckRepository;
import edu.cpsc488.brainfeed.flashcards.FlashcardAdminController;
import edu.cpsc488.brainfeed.flashcards.FlashcardController;
import edu.cpsc488.brainfeed.flashcards.FlashcardRepository;
import edu.cpsc488.brainfeed.quickcheck.QuickCheckAdminController;
import edu.cpsc488.brainfeed.quickcheck.QuickCheckController;
import edu.cpsc488.brainfeed.quickcheck.QuickCheckRepository;
import edu.cpsc488.brainfeed.goal.GoalController;
import edu.cpsc488.brainfeed.goal.GoalRepository;
import edu.cpsc488.brainfeed.history.WatchHistoryController;
import edu.cpsc488.brainfeed.history.WatchHistoryRepository;
import edu.cpsc488.brainfeed.learning.LearningProgressController;
import edu.cpsc488.brainfeed.learning.LearningProgressRepository;
import edu.cpsc488.brainfeed.learning.LearningProgressService;
import edu.cpsc488.brainfeed.mastery.MasteryController;
import edu.cpsc488.brainfeed.mastery.MasteryRepository;
import edu.cpsc488.brainfeed.progress.LeaderboardController;
import edu.cpsc488.brainfeed.progress.LeaderboardRepository;
import edu.cpsc488.brainfeed.review.MissedQuestionController;
import edu.cpsc488.brainfeed.review.MissedQuestionRepository;
import edu.cpsc488.brainfeed.saved.SavedVideoController;
import edu.cpsc488.brainfeed.saved.SavedVideoRepository;
import edu.cpsc488.brainfeed.saved.StudyNoteController;
import edu.cpsc488.brainfeed.saved.StudyNoteRepository;
import edu.cpsc488.brainfeed.study.QuizReportController;
import edu.cpsc488.brainfeed.study.QuizReportRepository;
import edu.cpsc488.brainfeed.topics.AiTopicRepository;
import edu.cpsc488.brainfeed.topics.TopicFinder;
import edu.cpsc488.brainfeed.topics.TopicFinderController;
import edu.cpsc488.brainfeed.topics.TopicReviewer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

// OWASP Top 10 A01: every private or admin route, wired like App.java, refuses the wrong person.
// Add new /api/me or /api/admin routes to the lists below.
class AccessControlTest {

    // [method, path, body]
    static final List<String[]> USER_ROUTES = List.of(
            new String[]{"GET", "/api/me/interests", null},
            new String[]{"PUT", "/api/me/interests", "{\"topicIds\":[1]}"},
            new String[]{"GET", "/api/me/video-feedback", null},
            new String[]{"PUT", "/api/me/video-feedback/video000001", "{\"feedback\":\"liked\"}"},
            new String[]{"DELETE", "/api/me/video-feedback/video000001", null},
            new String[]{"GET", "/api/me/playlists", null},
            new String[]{"POST", "/api/me/playlists", "{\"name\":\"Study\"}"},
            new String[]{"DELETE", "/api/me/playlists/1", null},
            new String[]{"PUT", "/api/me/playlists/1/videos/video000001", null},
            new String[]{"DELETE", "/api/me/playlists/1/videos/video000001", null},
            new String[]{"GET", "/api/me/saved-videos", null},
            new String[]{"POST", "/api/me/saved-videos/video000001", null},
            new String[]{"DELETE", "/api/me/saved-videos/video000001", null},
            new String[]{"GET", "/api/me/study-notes", null},
            new String[]{"PUT", "/api/me/study-notes/video000001", "{\"note\":\"x\"}"},
            new String[]{"GET", "/api/me/watch-history", null},
            new String[]{"PUT", "/api/me/watch-history/video000001", null},
            new String[]{"DELETE", "/api/me/watch-history/video000001", null},
            new String[]{"DELETE", "/api/me/watch-history", null},
            new String[]{"POST", "/api/me/topics", "{\"name\":\"Black Holes\"}"},
            new String[]{"GET", "/api/me/learning-progress", null},
            new String[]{"GET", "/api/me/learning-progress/export", null},
            new String[]{"PUT", "/api/me/learning-progress/video000001", "{\"status\":\"completed\"}"},
            new String[]{"POST", "/api/me/learning-progress/video000001/review", null},
            new String[]{"GET", "/api/me/missed-questions", null},
            new String[]{"POST", "/api/me/missed-questions/video000001/answers", "{\"question\":0,\"choice\":1}"},
            new String[]{"GET", "/api/me/review/due", null},
            new String[]{"PUT", "/api/me/quiz-reports/video000001", "{\"reason\":\"other\"}"},
            new String[]{"GET", "/api/me/leaderboard-visibility", null},
            new String[]{"PUT", "/api/me/leaderboard-visibility", "{\"showOnLeaderboard\":false}"},
            new String[]{"DELETE", "/api/me/account", "{\"password\":\"quiet lemon river walk\"}"},
            new String[]{"PUT", "/api/me/password",
                    "{\"currentPassword\":\"quiet lemon river walk\",\"newPassword\":\"brave otter sings loudly\"}"},
            new String[]{"PUT", "/api/me/username", "{\"username\":\"newname\",\"password\":\"quiet lemon river walk\"}"},
            new String[]{"GET", "/api/me/mfa", null},
            new String[]{"POST", "/api/me/mfa/setup", "{\"password\":\"quiet lemon river walk\"}"},
            new String[]{"POST", "/api/me/mfa/enable", "{\"code\":\"123456\"}"},
            new String[]{"POST", "/api/me/mfa/recovery-codes", "{\"password\":\"quiet lemon river walk\",\"code\":\"123456\"}"},
            new String[]{"DELETE", "/api/me/mfa", "{\"password\":\"quiet lemon river walk\",\"code\":\"123456\"}"},
            new String[]{"GET", "/api/me/flashcards", null},
            new String[]{"POST", "/api/me/flashcards", "{\"cardIds\":[1]}"},
            new String[]{"POST", "/api/me/flashcards/1/review", "{\"result\":\"got_it\"}"},
            new String[]{"DELETE", "/api/me/flashcards/1", null},
            new String[]{"GET", "/api/me/mastery", null},
            new String[]{"POST", "/api/me/mastery/topics/1/checkpoint", null},
            new String[]{"POST", "/api/me/mastery/topics/1/placement", null},
            new String[]{"POST", "/api/me/mastery/checkpoints/1/answers", "{\"question\":0,\"choice\":1}"},
            new String[]{"GET", "/api/me/goal", null},
            new String[]{"PUT", "/api/me/goal", "{\"dailyGoal\":10}"},
            new String[]{"GET", "/api/auth/me", null});

    static final List<String[]> ADMIN_ROUTES = List.of(
            new String[]{"GET", "/api/admin/stats", null},
            new String[]{"GET", "/api/admin/users", null},
            // the list filters don't change who gets in
            new String[]{"GET", "/api/admin/users?q=test&status=banned", null},
            new String[]{"GET", "/api/admin/videos?topic=1", null},
            new String[]{"GET", "/api/admin/readings?status=missing", null},
            new String[]{"GET", "/api/admin/actions?action=ban_user&q=test", null},
            new String[]{"PUT", "/api/admin/users/1/ban", "{\"reason\":\"x\"}"},
            new String[]{"DELETE", "/api/admin/users/1/ban", null},
            new String[]{"GET", "/api/admin/videos", null},
            new String[]{"GET", "/api/admin/banned-videos", null},
            new String[]{"PUT", "/api/admin/banned-videos/video000001", "{\"reason\":\"x\"}"},
            new String[]{"DELETE", "/api/admin/banned-videos/video000001", null},
            new String[]{"GET", "/api/admin/actions", null},
            new String[]{"GET", "/api/admin/security-log", null},
            new String[]{"GET", "/api/admin/actions/export", null},
            new String[]{"GET", "/api/admin/topics", null},
            new String[]{"DELETE", "/api/admin/topics/1", "{\"reason\":\"x\"}"},
            new String[]{"POST", "/api/admin/topics/1/approve", null},
            new String[]{"GET", "/api/admin/quiz-reports", null},
            new String[]{"POST", "/api/admin/quiz-reports/video000001/rewrite", "{\"reason\":\"x\"}"},
            new String[]{"DELETE", "/api/admin/quiz-reports/video000001", "{\"reason\":\"x\"}"},
            new String[]{"GET", "/api/admin/readings", null},
            new String[]{"POST", "/api/admin/readings/1/refresh", null},
            new String[]{"PUT", "/api/admin/readings/1/hidden", "{\"reason\":\"x\"}"},
            new String[]{"DELETE", "/api/admin/readings/1/hidden", null},
            new String[]{"PUT", "/api/admin/readings/1/picture-hidden?source=wikipedia", "{\"reason\":\"x\"}"},
            new String[]{"GET", "/api/admin/blocked-pictures", null},
            new String[]{"DELETE", "/api/admin/blocked-pictures/1", null},
            new String[]{"GET", "/api/admin/flashcards", null},
            new String[]{"GET", "/api/admin/flashcards?q=space", null},
            new String[]{"POST", "/api/admin/flashcards/1/rewrite", "{\"reason\":\"x\"}"},
            new String[]{"GET", "/api/admin/quick-checks", null},
            new String[]{"GET", "/api/admin/quick-checks?q=space", null},
            new String[]{"POST", "/api/admin/quick-checks/1/rewrite", "{\"reason\":\"x\"}"});

    ApiServer server;

    @BeforeEach
    void setUp() {
        TestDatabase.reset();
        var data = TestDatabase.get();
        Mfa mfa = TestMfa.service(data);
        AuthController auth = new AuthController(new UserRepository(data),
                new SessionRepository(data, Duration.ofDays(7), Duration.ofHours(24)),
                new PasswordHasher(new byte[32], 2), new PasswordPolicy(password -> false), mfa, false);
        TopicRepository topics = new TopicRepository(data);
        VideoRepository videos = new VideoRepository(data);
        server = new ApiServer(routes -> {
            auth.register(routes);
            new MfaController(auth, mfa).register(routes);
            new FeedController(topics, videos, auth, ids -> false).register(routes);
            new SavedVideoController(new SavedVideoRepository(data), auth).register(routes);
            new StudyNoteController(new StudyNoteRepository(data), auth).register(routes);
            AdminController admin = new AdminController(new AdminRepository(data), auth);
            admin.register(routes);
            new ExportController(new AdminRepository(data), admin).register(routes);
            new WatchHistoryController(new WatchHistoryRepository(data, WatchHistoryController.LIMIT), auth).register(routes);
            new PlaylistController(new PlaylistRepository(data), auth).register(routes);
            new LearningProgressController(
                    new LearningProgressService(new LearningProgressRepository(data)), auth).register(routes);
            AiTopicRepository aiTopics = new AiTopicRepository(data);
            new LeaderboardController(new LeaderboardRepository(data), auth).register(routes);
            new MissedQuestionController(new MissedQuestionRepository(data), auth).register(routes);
            new MasteryController(new MasteryRepository(data), auth).register(routes);
            new GoalController(new GoalRepository(data), auth).register(routes);
            FlashcardRepository flashcardSets = new FlashcardRepository(data);
            DeckRepository decks = new DeckRepository(data);
            new FlashcardController(flashcardSets, decks, auth).register(routes);
            new DeckController(decks, auth).register(routes);
            new FlashcardAdminController(flashcardSets, admin).register(routes);
            QuickCheckRepository quickChecks = new QuickCheckRepository(data);
            new QuickCheckController(quickChecks, auth).register(routes);
            new QuickCheckAdminController(quickChecks, admin).register(routes);
            new QuizReportController(new QuizReportRepository(data), auth).register(routes);
            new TopicFinderController(new TopicFinder(aiTopics), new TopicReviewer(aiTopics, null, Runnable::run),
                    ids -> false, auth).register(routes);
        });
    }

    @AfterEach
    void stop() {
        server.close();
    }

    @Test
    void guestsGet401OnEveryPrivateAndAdminRoute() {
        for (List<String[]> routes : List.of(USER_ROUTES, ADMIN_ROUTES)) {
            for (String[] route : routes) {
                assertEquals(401, server.send(route[0], route[1], route[2]).statusCode(), route[0] + " " + route[1]);
            }
        }
        // nothing was written along the way
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM admin_actions"));
    }

    @Test
    void signedInNonAdminsGet403OnEveryAdminRoute() {
        server.send("POST", "/api/auth/register",
                "{\"email\":\"test@sru.edu\",\"username\":\"testuser\",\"password\":\"quiet lemon river walk\"}");
        for (String[] route : ADMIN_ROUTES) {
            assertEquals(403, server.send(route[0], route[1], route[2]).statusCode(), route[0] + " " + route[1]);
        }
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM admin_actions"));
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM users WHERE banned_at IS NOT NULL"));
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM flashcard_sets"));
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM topics WHERE reading_hidden"));
    }

    @Test
    void adminsWithoutTwoStepGet403OnEveryAdminRoute() {
        server.send("POST", "/api/auth/register",
                "{\"email\":\"admin@sru.edu\",\"username\":\"testadmin\",\"password\":\"quiet lemon river walk\"}");
        long id = TestDatabase.number("SELECT id FROM users WHERE username = 'testadmin'");
        TestDatabase.makeAdminWithoutTwoStep(id);
        for (String[] route : ADMIN_ROUTES) {
            HttpResponse<String> refused = server.send(route[0], route[1], route[2]);
            assertEquals(403, refused.statusCode(), route[0] + " " + route[1]);
            assertEquals(AdminController.TWO_STEP_REQUIRED, server.json(refused).get("error").asText());
        }
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM admin_actions"));
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM topics WHERE reading_hidden"));

        // with two-step on, the same admin gets in
        TestDatabase.makeAdmin(id);
        assertEquals(200, server.get("/api/admin/stats").statusCode());
        assertEquals(200, server.get("/api/admin/actions/export").statusCode());
    }

    @Test
    void theOnlyPublicRoutesAreTheOnesMeantToBe() {
        // topics and the feed are public on purpose, so guests can browse (SECURITY.md)
        assertEquals(200, server.get("/api/topics").statusCode());
        assertEquals(200, server.get("/api/feed?topics=1&seed=1&page=0").statusCode());
        // public so guests can see who's ahead; it only ever shows usernames and scores
        assertEquals(200, server.get("/api/leaderboard").statusCode());
        // public like summaries, so guests can read cards; there's no such video or reading here
        assertEquals(200, server.get("/api/flashcards?topics=1&seed=1").statusCode());
        // per-video and per-reading flashcards are gone; cards live in the feed now
        assertEquals(404, server.get("/api/videos/video000001/flashcards").statusCode());
        assertEquals(404, server.get("/api/readings/1/flashcards").statusCode());
        // Quick checks are public like flashcards; the answer route only checks, guests save nothing
        assertEquals(200, server.get("/api/quick-checks?topics=1&seed=1").statusCode());
        assertEquals(404, server.send("POST", "/api/quick-checks/1/answer", "{\"choice\":0}").statusCode());
    }
}
