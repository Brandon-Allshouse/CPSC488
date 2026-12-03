package edu.cpsc488.brainfeed.admin;

import edu.cpsc488.brainfeed.db.TestDatabase;
import edu.cpsc488.brainfeed.topics.TopicReviewer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// Runs against the real test database (see TestDatabase).
class AdminRepositoryTest {

    AdminRepository admins;
    long admin;
    long user;
    int math;

    @BeforeEach
    void setUp() {
        admins = new AdminRepository(TestDatabase.get());
        TestDatabase.reset();
        admin = TestDatabase.addUser("testadmin");
        TestDatabase.makeAdmin(admin);
        user = TestDatabase.addUser("testuser");
        math = TestDatabase.topicId("Math");
    }

    @Test
    void banningLogsTheUserOutAndWritesTheLog() {
        TestDatabase.exec("INSERT INTO sessions (token_hash, user_id, expires_at) VALUES (repeat('a', 64), ?, now() + interval '1 day')", user);
        assertTrue(admins.banUser(admin, "203.0.113.5", user, "spam"));
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM sessions WHERE user_id = ?", user));
        assertEquals("spam", admins.findUser(user).orElseThrow().banReason());
        AdminRepository.AdminAction action = admins.recentActions(10).get(0);
        assertEquals("ban_user", action.action());
        assertEquals("testuser (#" + user + ")", action.target());
        assertEquals("203.0.113.5", action.ip());
        assertEquals("testadmin", action.admin());
    }

    @Test
    void adminsCantBeBanned() {
        assertFalse(admins.banUser(admin, null, admin, "oops"));
        // the database backs this up too
        assertThrows(RuntimeException.class,
                () -> TestDatabase.exec("UPDATE users SET banned_at = now(), ban_reason = 'x' WHERE id = ?", admin));
    }

    @Test
    void unbanning() {
        assertFalse(admins.unbanUser(admin, null, user));
        admins.banUser(admin, null, user, "spam");
        assertTrue(admins.unbanUser(admin, null, user));
        assertNull(admins.findUser(user).orElseThrow().bannedAt());
        assertEquals("unban_user", admins.recentActions(10).get(0).action());
    }

    @Test
    void searchTreatsWildcardsAsPlainText() {
        TestDatabase.addUser("test_user2");
        // "_" escaped, so it only matches a real underscore, not any character
        List<AdminRepository.AdminUser> found = admins.searchUsers(AdminController.likePattern("t_u"), 50);
        assertEquals(List.of("test_user2"), found.stream().map(AdminRepository.AdminUser::username).toList());
        assertTrue(admins.searchUsers(AdminController.likePattern("%"), 50).isEmpty());
    }

    @Test
    void banningAVideoRemovesItAndKeepsItOut() {
        TestDatabase.addVideo("video000001", math);
        TestDatabase.exec("INSERT INTO user_video_feedback (user_id, youtube_id, feedback) VALUES (?, 'video000001', 'liked')", user);
        admins.banVideo(admin, null, "video000001", "off-topic");
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM videos"));
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM user_video_feedback"));
        AdminRepository.BannedVideo banned = admins.bannedVideos(10).get(0);
        assertEquals("Video video000001", banned.title());
        assertEquals("off-topic", banned.reason());
        assertTrue(admins.unbanVideo(admin, null, "video000001"));
        assertFalse(admins.unbanVideo(admin, null, "video000001"));
    }

    @Test
    void unknownUsersArentFoundOrBanned() {
        assertTrue(admins.findUser(999_999).isEmpty());
        assertFalse(admins.banUser(admin, null, 999_999, "spam"));
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM admin_actions"));
    }

    @Test
    void videoSearchMatchesTitleChannelOrId() {
        TestDatabase.addVideo("video000001", math);
        TestDatabase.addVideo("video000002", math);
        assertEquals(1, admins.searchVideos(AdminController.likePattern("video000002"), 50).size());
        assertEquals(2, admins.searchVideos(AdminController.likePattern("test channel"), 50).size());
        assertEquals("Math", admins.searchVideos(AdminController.likePattern("Video video000001"), 50).get(0).topic());
        assertTrue(admins.searchVideos(AdminController.likePattern("no such video"), 50).isEmpty());
    }

    @Test
    void aVideoWeHaventFetchedCanStillBeBanned() {
        // so an admin can block a known bad video before a refresh ever brings it in
        admins.banVideo(admin, null, "video000009", "spam");
        AdminRepository.BannedVideo banned = admins.bannedVideos(10).get(0);
        assertEquals("video000009", banned.youtubeId());
        assertNull(banned.title());
        assertEquals("testadmin", banned.bannedBy());
    }

    @Test
    void banningTheSameVideoAgainJustUpdatesTheReason() {
        admins.banVideo(admin, null, "video000001", "spam");
        admins.banVideo(admin, null, "video000001", "off-topic");
        assertEquals(1, TestDatabase.number("SELECT count(*) FROM banned_videos"));
        assertEquals("off-topic", admins.bannedVideos(10).get(0).reason());
        // both bans are in the log
        assertEquals(2, TestDatabase.number("SELECT count(*) FROM admin_actions WHERE action = 'ban_video'"));
    }

    @Test
    void anAdminsIpIsStoredOnlyWhenItsReal() {
        admins.banVideo(admin, "not an ip", "video000001", "spam");
        assertNull(TestDatabase.text("SELECT host(ip) FROM admin_actions"));
    }

    @Test
    void statsCountEverything() {
        TestDatabase.addVideo("video000001", math);
        admins.banUser(admin, null, user, "spam");
        AdminRepository.Stats stats = admins.stats();
        assertEquals(2, stats.users());
        assertEquals(1, stats.bannedUsers());
        assertEquals(1, stats.admins());
        assertEquals(1, stats.videos());
    }

    @Test
    void removingAnAiTopicBlocksTheNameAndLogsIt() {
        int space = TestDatabase.topicId("Space");
        int topic = (int) TestDatabase.number("INSERT INTO topics (parent_id, name, search_query, source, created_by) "
                + "VALUES (?, 'Comets', 'comets', 'ai', ?) RETURNING id", space, user);
        TestDatabase.addVideo("video000001", topic);
        TestDatabase.exec("INSERT INTO user_interests (user_id, topic_id) VALUES (?, ?)", user, topic);

        AdminRepository.AiTopic listed = admins.aiTopics(10).get(0);
        assertEquals("Comets", listed.name());
        assertEquals("Space", listed.subject());
        assertEquals("testuser", listed.addedBy());
        assertEquals(1, listed.picks());

        assertTrue(admins.removeAiTopic(admin, "203.0.113.5", topic, "not educational"));
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM topics WHERE id = ?", topic));
        // its videos and picks go with it
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM videos"));
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM user_interests"));
        assertEquals("comets", TestDatabase.text("SELECT name_lower FROM banned_topic_names"));
        AdminRepository.AdminAction action = admins.recentActions(10).get(0);
        assertEquals("remove_topic", action.action());
        assertEquals("Comets (#" + topic + ")", action.target());
    }

    @Test
    void removingASubjectRemovesItsTopics() {
        int subject = (int) TestDatabase.number("INSERT INTO topics (name, search_query, source, created_by) "
                + "VALUES ('Cooking', 'cooking', 'ai', ?) RETURNING id", user);
        TestDatabase.exec("INSERT INTO topics (parent_id, name, search_query, source, created_by) VALUES (?, 'Baking Bread', 'bread', 'ai', ?)", subject, user);
        assertTrue(admins.removeAiTopic(admin, null, subject, "spam"));
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM topics WHERE source = 'ai'"));
    }

    // SECURITY.md gap 17: topics the AI review hasn't cleared are only seen by their followers.
    @Test
    void topicsNeedingAnAdminComeFirstWithTheirStatus() {
        int listed = addAiTopic("Comets", "now()", false);
        int waiting = addAiTopic("Knitting", null, false);
        int held = addAiTopic("Origami", "now()", true);
        List<AdminRepository.AiTopic> topics = admins.aiTopics(10);
        assertEquals(List.of(held, waiting, listed), topics.stream().map(AdminRepository.AiTopic::id).toList());
        assertEquals(List.of(AdminRepository.TOPIC_HELD, AdminRepository.TOPIC_WAITING, AdminRepository.TOPIC_LISTED),
                topics.stream().map(AdminRepository.AiTopic::status).toList());
    }

    @Test
    void approvingAHeldTopicListsItAndIsLogged() {
        int held = addAiTopic("Origami", "now() - interval '1 hour'", true);
        String reviewedAt = TestDatabase.text("SELECT reviewed_at FROM topics WHERE id = ?", held);
        assertTrue(admins.approveAiTopic(admin, "203.0.113.5", held));
        assertEquals("t", TestDatabase.text("SELECT listed FROM topics WHERE id = ?", held));
        assertEquals("f", TestDatabase.text("SELECT held_for_admin FROM topics WHERE id = ?", held));
        // the review's own time stays
        assertEquals(reviewedAt, TestDatabase.text("SELECT reviewed_at FROM topics WHERE id = ?", held));
        AdminRepository.AdminAction action = admins.recentActions(10).get(0);
        assertEquals("approve_topic", action.action());
        assertEquals("Origami (#" + held + ")", action.target());
        assertEquals("203.0.113.5", action.ip());
    }

    @Test
    void approvingAWaitingTopicStopsTheReviewOverrulingTheAdmin() {
        int waiting = addAiTopic("Knitting", null, false);
        assertTrue(admins.approveAiTopic(admin, null, waiting));
        assertEquals("t", TestDatabase.text("SELECT listed FROM topics WHERE id = ?", waiting));
        // counts as reviewed by this version, so TopicReviewer.pending skips it
        assertEquals(TopicReviewer.REVIEW_VERSION, TestDatabase.number("SELECT review_version FROM topics WHERE id = ?", waiting));
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM topics WHERE source = 'ai' AND reviewed_at IS NULL"));
    }

    @Test
    void onlyTopicsNotEveryoneSeesCanBeApproved() {
        int listed = addAiTopic("Comets", "now()", false);
        assertFalse(admins.approveAiTopic(admin, null, listed));
        assertFalse(admins.approveAiTopic(admin, null, math));
        assertFalse(admins.approveAiTopic(admin, null, 99_999));
        assertTrue(admins.recentActions(10).isEmpty());
    }

    @Test
    void approvingTwiceIsLoggedOnce() {
        int held = addAiTopic("Origami", "now()", true);
        assertTrue(admins.approveAiTopic(admin, null, held));
        assertFalse(admins.approveAiTopic(admin, null, held));
        assertEquals(1, admins.recentActions(10).size());
    }

    private List<String> usernames(String search, AdminRepository.UserStatus status) {
        return admins.searchUsers(AdminController.likePattern(search), status, 50).stream()
                .map(AdminRepository.AdminUser::username).toList();
    }

    @Test
    void userSearchFiltersByStatus() {
        long banned = TestDatabase.addUser("testuser2");
        admins.banUser(admin, null, banned, "spam");
        // newest first
        assertEquals(List.of("testuser2", "testuser", "testadmin"), usernames("", AdminRepository.UserStatus.ALL));
        assertEquals(List.of("testuser"), usernames("", AdminRepository.UserStatus.ACTIVE));
        assertEquals(List.of("testuser2"), usernames("", AdminRepository.UserStatus.BANNED));
        assertEquals(List.of("testadmin"), usernames("", AdminRepository.UserStatus.ADMIN));
        // the search and the filter both apply
        assertEquals(List.of("testuser2"), usernames("testuser", AdminRepository.UserStatus.BANNED));
        assertTrue(usernames("testadmin", AdminRepository.UserStatus.BANNED).isEmpty());
        // the old call still lists everyone
        assertEquals(3, admins.searchUsers(AdminController.likePattern(""), 50).size());
    }

    private List<String> videoIds(String search, Integer topicId) {
        return admins.searchVideos(AdminController.likePattern(search), topicId, 50).stream()
                .map(AdminRepository.AdminVideo::youtubeId).sorted().toList();
    }

    @Test
    void videoSearchByASubjectIncludesItsSubTopics() {
        int algebra = TestDatabase.topicId("Algebra 2");
        int space = TestDatabase.topicId("Space");
        TestDatabase.addVideo("video000001", math);
        TestDatabase.addVideo("video000002", algebra);
        TestDatabase.addVideo("video000003", space);
        assertEquals(List.of("video000001", "video000002", "video000003"), videoIds("", null));
        // Algebra 2 is under Math, so picking Math finds it too
        assertEquals(List.of("video000001", "video000002"), videoIds("", math));
        // a sub-topic is only itself
        assertEquals(List.of("video000002"), videoIds("", algebra));
        assertEquals(List.of("video000003"), videoIds("", space));
        assertEquals(List.of("video000002"), videoIds("video000002", math));
        assertTrue(videoIds("video000003", math).isEmpty());
        assertTrue(videoIds("", 999_999).isEmpty());
    }

    private List<String> actionTargets(String action, String search) {
        return admins.recentActions(action, AdminController.likePattern(search), 50).stream()
                .map(AdminRepository.AdminAction::target).toList();
    }

    @Test
    void actionLogFiltersByActionAndSearch() {
        long other = TestDatabase.addUser("testuser2");
        admins.banUser(admin, null, user, "spam links");
        admins.banUser(admin, null, other, "rude comments");
        admins.unbanUser(admin, null, user);
        admins.banVideo(admin, null, "video000001", "off-topic");
        // a removal by the AI review: no admin, no IP, no reason
        TestDatabase.exec("INSERT INTO admin_actions (admin_id, ip, action, target) VALUES (NULL, NULL, 'remove_topic', 'Bad Topic (#99)')");

        assertEquals(5, actionTargets(null, "").size());
        assertEquals(List.of("testuser2 (#" + other + ")", "testuser (#" + user + ")"), actionTargets("ban_user", ""));
        assertEquals(List.of("video000001"), actionTargets("ban_video", ""));
        assertTrue(actionTargets("hide_reading", "").isEmpty());
        // matches the target, the reason or the admin, any case
        assertEquals(List.of("testuser2 (#" + other + ")"), actionTargets(null, "TESTUSER2"));
        assertEquals(List.of("testuser2 (#" + other + ")"), actionTargets(null, "rude"));
        assertEquals(4, actionTargets(null, "testadmin").size());
        assertEquals(List.of("Bad Topic (#99)"), actionTargets(null, "ai review"));
        // both at once
        assertEquals(List.of("testuser (#" + user + ")"), actionTargets("unban_user", "testuser"));
        assertTrue(actionTargets("unban_user", "rude").isEmpty());
        // a wildcard is plain text
        assertTrue(actionTargets(null, "%").isEmpty());
        // the export's call still gets everything
        assertEquals(5, admins.recentActions(50).size());
    }

    @Test
    void actionLogKeepsOnlyTheNewestMatches() {
        for (int i = 1; i <= 3; i++) {
            admins.banVideo(admin, null, "video00000" + i, "spam");
        }
        admins.banUser(admin, null, user, "spam");
        // the limit applies after the filter, so the user ban isn't what fills it
        List<AdminRepository.AdminAction> two = admins.recentActions("ban_video", AdminController.likePattern(""), 2);
        assertEquals(List.of("video000003", "video000002"), two.stream().map(AdminRepository.AdminAction::target).toList());
    }

    /** A typed topic under Space, reviewed at reviewedAt (SQL, or null for not yet), maybe held. */
    private int addAiTopic(String name, String reviewedAt, boolean held) {
        return (int) TestDatabase.number("INSERT INTO topics (parent_id, name, search_query, source, created_by, "
                + "reviewed_at, held_for_admin) VALUES (?, ?, 'q', 'ai', ?, " + (reviewedAt == null ? "NULL" : reviewedAt)
                + ", ?) RETURNING id", TestDatabase.topicId("Space"), name, user, held);
    }

    @Test
    void seededTopicsCantBeRemoved() {
        assertFalse(admins.removeAiTopic(admin, null, math, "nope"));
        assertEquals(1, TestDatabase.number("SELECT count(*) FROM topics WHERE id = ?", math));
        assertTrue(admins.recentActions(10).isEmpty());
    }

    @Test
    void removalsByTheAiReviewSayAiReviewInTheLog() {
        // TopicReviewer logs with no admin and no IP
        TestDatabase.exec("INSERT INTO admin_actions (admin_id, ip, action, target, reason) "
                + "VALUES (NULL, NULL, 'remove_topic', 'Bad Topic (#99)', 'Removed automatically')");
        assertEquals(AdminRepository.AI_REVIEW, admins.recentActions(10).get(0).admin());
    }

    @Test
    void actionsByADeletedAdminStillShowNoName() {
        TestDatabase.exec("INSERT INTO admin_actions (admin_id, ip, action, target, reason) "
                + "VALUES (NULL, CAST('192.0.2.1' AS inet), 'remove_topic', 'Comets (#5)', 'spam')");
        assertNull(admins.recentActions(10).get(0).admin());
    }
}
