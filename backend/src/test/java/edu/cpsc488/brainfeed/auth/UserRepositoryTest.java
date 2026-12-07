package edu.cpsc488.brainfeed.auth;

import edu.cpsc488.brainfeed.ApiException;
import edu.cpsc488.brainfeed.admin.AdminRepository;
import edu.cpsc488.brainfeed.db.TestDatabase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// Runs against the real test database (see TestDatabase).
class UserRepositoryTest {

    UserRepository users;

    @BeforeEach
    void setUp() {
        users = new UserRepository(TestDatabase.get());
        TestDatabase.reset();
    }

    @Test
    void createsAUserAndFindsThemAgain() {
        User user = users.create("test@sru.edu", "testuser", TestDatabase.FAKE_HASH, "192.0.2.10");
        assertEquals("testuser", users.findById(user.id()).orElseThrow().username());
        UserRepository.Credentials found = users.findByEmail("test@sru.edu").orElseThrow();
        assertEquals(TestDatabase.FAKE_HASH, found.passwordHash());
        assertFalse(found.banned());
        assertFalse(found.mfaEnabled());
        assertEquals("192.0.2.10", TestDatabase.text("SELECT host(signup_ip) FROM users WHERE id = ?", user.id()));
    }

    @Test
    void emailsAndUsernamesAreUnique() {
        users.create("test@sru.edu", "testuser", TestDatabase.FAKE_HASH, null);
        ApiException email = assertThrows(ApiException.class,
                () -> users.create("test@sru.edu", "otheruser", TestDatabase.FAKE_HASH, null));
        assertEquals(409, email.status());
        assertTrue(email.getMessage().contains("email"));
        // usernames are compared ignoring case
        ApiException name = assertThrows(ApiException.class,
                () -> users.create("other@sru.edu", "TESTUSER", TestDatabase.FAKE_HASH, null));
        assertTrue(name.getMessage().contains("username"));
    }

    @Test
    void theDatabaseOnlyAcceptsArgon2idHashes() {
        // a backstop in case code ever tried to store a plain password
        assertThrows(RuntimeException.class, () -> users.create("test@sru.edu", "testuser", "simple test password", null));
    }

    @Test
    void theDatabaseRefusesBadEmailsAndUsernames() {
        assertThrows(RuntimeException.class, () -> users.create("Test@SRU.edu", "testuser", TestDatabase.FAKE_HASH, null));
        assertThrows(RuntimeException.class, () -> users.create("test@sru.edu", "no spaces", TestDatabase.FAKE_HASH, null));
    }

    @Test
    void loginLearnsWhetherToAskForACodeInTheSameQuery() {
        User user = users.create("test@sru.edu", "testuser", TestDatabase.FAKE_HASH, null);
        // a setup that was never confirmed doesn't count
        TestDatabase.exec("INSERT INTO user_mfa (user_id, secret_encrypted) VALUES (?, ?)", user.id(), new byte[49]);
        assertFalse(users.findByEmail("test@sru.edu").orElseThrow().mfaEnabled());
        TestDatabase.exec("UPDATE user_mfa SET enabled_at = now() WHERE user_id = ?", user.id());
        assertTrue(users.findByEmail("test@sru.edu").orElseThrow().mfaEnabled());
    }

    @Test
    void bannedUsersAreInvisibleToSessionsButLoginKnows() {
        User user = users.create("test@sru.edu", "testuser", TestDatabase.FAKE_HASH, null);
        TestDatabase.exec("UPDATE users SET banned_at = now(), ban_reason = 'spam' WHERE id = ?", user.id());
        assertTrue(users.findById(user.id()).isEmpty());
        assertTrue(users.findByEmail("test@sru.edu").orElseThrow().banned());
    }

    @Test
    void unknownIpsAreStoredAsNull() {
        User user = users.create("test@sru.edu", "testuser", TestDatabase.FAKE_HASH, "not an ip");
        assertEquals(null, TestDatabase.text("SELECT signup_ip::text FROM users WHERE id = ?", user.id()));
        users.recordLogin(user.id(), "198.51.100.7");
        assertEquals("198.51.100.7", TestDatabase.text("SELECT host(last_login_ip) FROM users WHERE id = ?", user.id()));
    }

    @Test
    void deletingAnAccountRemovesEverythingThatsTheirs() {
        long user = TestDatabase.addUser("testuser");
        long other = TestDatabase.addUser("otheruser");
        int math = TestDatabase.topicId("Math");
        TestDatabase.addVideo("video000001", math);
        for (long id : new long[]{user, other}) {
            TestDatabase.exec("INSERT INTO sessions (token_hash, user_id, expires_at) VALUES (?, ?, now() + interval '1 day')",
                    (id == user ? "a" : "b").repeat(64), id);
            TestDatabase.exec("INSERT INTO user_interests (user_id, topic_id) VALUES (?, ?)", id, math);
            TestDatabase.exec("INSERT INTO user_video_feedback (user_id, youtube_id, feedback) VALUES (?, 'video000001', 'liked')", id);
            TestDatabase.exec("INSERT INTO watch_history (user_id, youtube_id) VALUES (?, 'video000001')", id);
            TestDatabase.exec("INSERT INTO saved_videos (user_id, youtube_id) VALUES (?, 'video000001')", id);
            TestDatabase.exec("INSERT INTO playlists (user_id, name) VALUES (?, 'Study')", id);
            TestDatabase.exec("INSERT INTO quiz_streaks (user_id, current_days, last_day) VALUES (?, 1, current_date)", id);
            TestDatabase.exec("INSERT INTO streak_freezes_used (user_id, day) VALUES (?, current_date - 1)", id);
            TestDatabase.exec("INSERT INTO flashcard_review_days (user_id, day, reviews) VALUES (?, current_date, 3)", id);
            TestDatabase.exec("INSERT INTO user_mfa (user_id, secret_encrypted, enabled_at) VALUES (?, ?, now())",
                    id, new byte[49]);
            TestDatabase.exec("INSERT INTO mfa_recovery_codes (user_id, code_hash) VALUES (?, ?)", id, "c".repeat(64));
            TestDatabase.exec("INSERT INTO mfa_pending_logins (token_hash, user_id, expires_at) VALUES (?, ?, now() + interval '5 minutes')",
                    (id == user ? "d" : "e").repeat(64), id);
        }

        assertEquals(UserRepository.Deleted.DELETED, users.delete(user));

        assertEquals(0, TestDatabase.number("SELECT count(*) FROM users WHERE id = ?", user));
        // nothing of theirs is left, and the other user keeps everything
        for (String table : new String[]{"sessions", "user_interests", "user_video_feedback", "watch_history",
                "saved_videos", "playlists", "quiz_streaks", "streak_freezes_used", "flashcard_review_days", "user_mfa",
                "mfa_recovery_codes", "mfa_pending_logins"}) {
            assertEquals(0, TestDatabase.number("SELECT count(*) FROM " + table + " WHERE user_id = ?", user), table);
            assertEquals(1, TestDatabase.number("SELECT count(*) FROM " + table + " WHERE user_id = ?", other), table);
        }
    }

    @Test
    void theAdminLogForgetsWhoTheDeletedAccountWas() {
        long admin = TestDatabase.addUser("testadmin");
        TestDatabase.makeAdmin(admin);
        long user = TestDatabase.addUser("testuser");
        // "name (#12)" is the end of "name (#112)" too, so check only the exact id is changed
        long lookalike = TestDatabase.number("INSERT INTO users (id, email, username, password_hash) VALUES (?, ?, ?, ?) RETURNING id",
                Long.parseLong("1" + user), "other@sru.edu", "otheruser", TestDatabase.FAKE_HASH);
        for (long target : new long[]{user, lookalike}) {
            TestDatabase.exec("INSERT INTO admin_actions (admin_id, ip, action, target, reason) "
                    + "SELECT ?, '192.0.2.1', 'ban_user', username || ' (#' || id || ')', 'spam' FROM users WHERE id = ?", admin, target);
        }

        assertEquals(UserRepository.Deleted.DELETED, users.delete(user));

        assertEquals("deleted account,otheruser (#" + lookalike + ")",
                TestDatabase.text("SELECT string_agg(target, ',' ORDER BY id) FROM admin_actions"));
        // the bans, their reasons and the admin who did them stay, for accountability
        assertEquals(2, TestDatabase.number("SELECT count(*) FROM admin_actions WHERE admin_id = ? AND reason = 'spam'", admin));
    }

    @Test
    void aDeletedAdminsActionsLoseTheirIp() {
        long admin = TestDatabase.addUser("testadmin");
        long otherAdmin = TestDatabase.addUser("otheradmin");
        TestDatabase.makeAdmin(admin);
        TestDatabase.makeAdmin(otherAdmin);
        TestDatabase.exec("INSERT INTO admin_actions (admin_id, ip, action, target, reason) VALUES (?, '192.0.2.1', 'ban_video', 'video000001', 'spam')", admin);
        TestDatabase.exec("INSERT INTO admin_actions (admin_id, ip, action, target, reason) VALUES (?, '192.0.2.2', 'ban_video', 'video000002', 'spam')", otherAdmin);

        assertEquals(UserRepository.Deleted.DELETED, users.delete(admin));

        assertEquals(1, TestDatabase.number("SELECT count(*) FROM admin_actions WHERE admin_id IS NULL AND ip IS NULL"));
        assertEquals("192.0.2.2", TestDatabase.text("SELECT host(ip) FROM admin_actions WHERE admin_id = ?", otherAdmin));
    }

    @Test
    void aDeletedAdminsTopicRemovalsArentCreditedToTheAiReview() {
        // with no admin and no IP left, the row looked exactly like one the AI review wrote
        long admin = TestDatabase.addUser("testadmin");
        long otherAdmin = TestDatabase.addUser("otheradmin");
        TestDatabase.makeAdmin(admin);
        TestDatabase.makeAdmin(otherAdmin);
        TestDatabase.exec("INSERT INTO admin_actions (admin_id, ip, action, target, reason) VALUES (?, '192.0.2.1', 'remove_topic', 'Comets (#5)', 'spam')", admin);
        TestDatabase.exec("INSERT INTO admin_actions (admin_id, action, target, reason) VALUES (NULL, 'remove_topic', 'Bad Topic (#6)', 'Removed automatically')");

        assertEquals(UserRepository.Deleted.DELETED, users.delete(admin));

        List<AdminRepository.AdminAction> actions = new AdminRepository(TestDatabase.get()).recentActions(10);
        AdminRepository.AdminAction byPerson = actions.stream().filter(a -> a.target().startsWith("Comets")).findFirst().orElseThrow();
        AdminRepository.AdminAction byAi = actions.stream().filter(a -> a.target().startsWith("Bad Topic")).findFirst().orElseThrow();
        assertNull(byPerson.admin());
        assertNull(byPerson.ip());
        assertEquals(AdminRepository.AI_REVIEW, byAi.admin());
    }

    @Test
    void theLastAdminCantBeDeleted() {
        long admin = TestDatabase.addUser("testadmin");
        TestDatabase.makeAdmin(admin);
        TestDatabase.exec("INSERT INTO admin_actions (admin_id, ip, action, target, reason) VALUES (?, '192.0.2.1', 'ban_video', 'video000001', 'spam')", admin);

        assertEquals(UserRepository.Deleted.LAST_ADMIN, users.delete(admin));

        // nothing changed, not even the log's IP
        assertEquals(1, TestDatabase.number("SELECT count(*) FROM users WHERE id = ?", admin));
        assertEquals("192.0.2.1", TestDatabase.text("SELECT host(ip) FROM admin_actions"));
        assertEquals(UserRepository.Deleted.NOT_FOUND, users.delete(admin + 1000));
    }

    @Test
    void twoAdminsDeletingThemselvesAtOnceLeaveOneAdmin() throws Exception {
        long first = TestDatabase.addUser("testadmin");
        long second = TestDatabase.addUser("otheradmin");
        TestDatabase.makeAdmin(first);
        TestDatabase.makeAdmin(second);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<UserRepository.Deleted> a = pool.submit(() -> users.delete(first));
            Future<UserRepository.Deleted> b = pool.submit(() -> users.delete(second));
            assertEquals(Set.of(UserRepository.Deleted.DELETED, UserRepository.Deleted.LAST_ADMIN), Set.of(a.get(), b.get()));
        } finally {
            pool.shutdown();
        }
        assertEquals(1, TestDatabase.number("SELECT count(*) FROM users WHERE is_admin"));
    }
}
