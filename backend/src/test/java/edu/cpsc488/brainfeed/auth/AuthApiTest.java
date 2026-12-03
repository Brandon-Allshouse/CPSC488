package edu.cpsc488.brainfeed.auth;

import edu.cpsc488.brainfeed.ApiServer;
import edu.cpsc488.brainfeed.db.TestDatabase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

// Sign up, log in and out over real HTTP against the real test database (SECURITY.md, NIST SP 800-63B).
class AuthApiTest {

    static final String PASSWORD = "quiet lemon river walk";
    static final String REGISTER = "{\"email\":\"test@sru.edu\",\"username\":\"testuser\",\"password\":\"" + PASSWORD + "\"}";
    static final String LOGIN = "{\"email\":\"test@sru.edu\",\"password\":\"" + PASSWORD + "\"}";
    static final String WRONG = "{\"email\":\"test@sru.edu\",\"password\":\"not the right password\"}";

    ApiServer server;

    /** The real auth controller on the test database, with fast hashing and the breach check off. */
    static AuthController auth(boolean https) {
        var data = TestDatabase.get();
        // breach check off: tests shouldn't call Have I Been Pwned
        return new AuthController(new UserRepository(data),
                new SessionRepository(data, Duration.ofDays(7), Duration.ofHours(24)),
                new PasswordHasher(new byte[32], 2), new PasswordPolicy(password -> false), TestMfa.service(data), https);
    }

    @BeforeEach
    void setUp() {
        TestDatabase.reset();
        AuthController auth = auth(false);
        server = new ApiServer(auth::register);
    }

    @AfterEach
    void stop() {
        server.close();
    }

    // The session cookie a response set, under either name (__Host- is only used over HTTPS).
    String sessionCookie(HttpResponse<String> response) {
        return response.headers().allValues("Set-Cookie").stream()
                .filter(c -> c.startsWith("brainfeed_session=") || c.startsWith("__Host-brainfeed_session="))
                .findFirst().orElse("");
    }

    @Test
    void signUpLogsYouInWithAHardenedCookie() {
        HttpResponse<String> response = server.send("POST", "/api/auth/register", REGISTER);
        assertEquals(201, response.statusCode());
        assertEquals("testuser", server.json(response).get("user").get("username").asText());
        String cookie = sessionCookie(response);
        assertTrue(cookie.contains("HttpOnly"), cookie);
        assertTrue(cookie.contains("SameSite=Strict"), cookie);
        assertTrue(cookie.contains("Path=/"), cookie);
        assertEquals(200, server.get("/api/auth/me").statusCode());
    }

    @Test
    void theStoredPasswordIsAnArgon2idHash() {
        server.send("POST", "/api/auth/register", REGISTER);
        String hash = TestDatabase.text("SELECT password_hash FROM users");
        assertTrue(hash.startsWith("$argon2id$"));
        assertFalse(hash.contains(PASSWORD));
    }

    @Test
    void responsesNeverIncludeThePasswordHashOrIps() {
        HttpResponse<String> response = server.send("POST", "/api/auth/register", REGISTER);
        assertFalse(response.body().contains("argon2"));
        assertFalse(response.body().toLowerCase().contains("ip"));
    }

    @Test
    void wrongPasswordAndUnknownEmailGetTheSameMessage() {
        server.send("POST", "/api/auth/register", REGISTER);
        server.clearCookies();
        HttpResponse<String> wrong = server.send("POST", "/api/auth/login", WRONG);
        HttpResponse<String> unknown = server.send("POST", "/api/auth/login",
                "{\"email\":\"nobody@sru.edu\",\"password\":\"" + PASSWORD + "\"}");
        assertEquals(401, wrong.statusCode());
        assertEquals(wrong.statusCode(), unknown.statusCode());
        assertEquals(wrong.body(), unknown.body());
    }

    @Test
    void everyLoginGetsANewSessionToken() {
        String first = sessionCookie(server.send("POST", "/api/auth/register", REGISTER));
        String second = sessionCookie(server.send("POST", "/api/auth/login", LOGIN));
        assertNotEquals(first, second);
        // and the old session is gone (prevents session fixation)
        assertEquals(1, TestDatabase.number("SELECT count(*) FROM sessions"));
    }

    @Test
    void signingUpWhileLoggedInEndsTheOldSession() {
        // the browser's old session must not stay usable in the database after switching accounts
        server.send("POST", "/api/auth/register", REGISTER);
        server.send("POST", "/api/auth/register",
                "{\"email\":\"other@sru.edu\",\"username\":\"otheruser\",\"password\":\"" + PASSWORD + "\"}");
        assertEquals(1, TestDatabase.number("SELECT count(*) FROM sessions"));
        assertEquals("otheruser", server.json(server.get("/api/auth/me")).get("user").get("username").asText());
    }

    @Test
    void oversizedLoginInputIsTheUsualGenericError() {
        // can't be a real account, so it's refused without hashing, but the message gives nothing away
        server.send("POST", "/api/auth/register", REGISTER);
        server.clearCookies();
        HttpResponse<String> wrong = server.send("POST", "/api/auth/login", WRONG);
        HttpResponse<String> huge = server.send("POST", "/api/auth/login",
                "{\"email\":\"test@sru.edu\",\"password\":\"" + "a".repeat(PasswordPolicy.MAX_LENGTH + 1) + "\"}");
        assertEquals(401, huge.statusCode());
        assertEquals(wrong.body(), huge.body());
    }

    @Test
    void missingFieldsAre400() {
        assertEquals(400, server.send("POST", "/api/auth/login", "{\"email\":\"test@sru.edu\"}").statusCode());
        assertEquals(400, server.send("POST", "/api/auth/login", "{}").statusCode());
        assertEquals(400, server.send("POST", "/api/auth/register",
                "{\"email\":\"not an email\",\"username\":\"testuser\",\"password\":\"" + PASSWORD + "\"}").statusCode());
        assertEquals(400, server.send("POST", "/api/auth/register",
                "{\"email\":\"test@sru.edu\",\"username\":\"a b\",\"password\":\"" + PASSWORD + "\"}").statusCode());
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM users"));
    }

    @Test
    void logoutWithoutASessionStillWorks() {
        assertEquals(204, server.send("POST", "/api/auth/logout", null).statusCode());
    }

    @Test
    void logoutEndsTheSessionOnTheServer() {
        server.send("POST", "/api/auth/register", REGISTER);
        assertEquals(204, server.send("POST", "/api/auth/logout", null).statusCode());
        assertEquals(401, server.get("/api/auth/me").statusCode());
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM sessions"));
    }

    @Test
    void tooManyWrongPasswordsFromOneIpAreThrottled() {
        server.send("POST", "/api/auth/register", REGISTER);
        server.clearCookies();
        for (int i = 0; i < 10; i++) {
            assertEquals(401, server.send("POST", "/api/auth/login", WRONG).statusCode());
        }
        assertEquals(429, server.send("POST", "/api/auth/login", WRONG).statusCode());
        // even the right password waits now, so guessing can't continue
        assertEquals(429, server.send("POST", "/api/auth/login", LOGIN).statusCode());
    }

    @Test
    void sendingWrongPasswordsAllAtOnceStillOnlyGetsTenGuesses() throws Exception {
        server.send("POST", "/api/auth/register", REGISTER);
        server.clearCookies();
        // before the fix every request passed the check before any failure was counted, so a
        // burst got a full password check each instead of stopping at 10
        ExecutorService pool = Executors.newFixedThreadPool(30);
        try {
            List<Future<Integer>> results = new ArrayList<>();
            for (int i = 0; i < 30; i++) {
                results.add(pool.submit(() -> server.send("POST", "/api/auth/login", WRONG).statusCode()));
            }
            int checked = 0;
            for (Future<Integer> result : results) {
                int status = result.get();
                assertTrue(status == 401 || status == 429, "status " + status);
                if (status == 401) {
                    checked++;
                }
            }
            assertEquals(10, checked);
        } finally {
            pool.shutdownNow();
        }
        assertEquals(429, server.send("POST", "/api/auth/login", LOGIN).statusCode());
    }

    @Test
    void tooManySignUpsFromOneIpAreThrottled() {
        // bad sign-ups count too, since they still cost a breach check or a hash
        for (int i = 0; i < 20; i++) {
            assertEquals(400, server.send("POST", "/api/auth/register",
                    "{\"email\":\"not an email\",\"username\":\"testuser\",\"password\":\"x\"}").statusCode());
        }
        assertEquals(429, server.send("POST", "/api/auth/register", REGISTER).statusCode());
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM users"));
    }

    @Test
    void signUpsSentAllAtOnceStillStopAtTwenty() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(30);
        try {
            List<Future<Integer>> results = new ArrayList<>();
            for (int i = 0; i < 60; i++) {
                results.add(pool.submit(() -> server.send("POST", "/api/auth/register",
                        "{\"email\":\"not an email\",\"username\":\"testuser\",\"password\":\"x\"}").statusCode()));
            }
            int checked = 0;
            for (Future<Integer> result : results) {
                int status = result.get();
                assertTrue(status == 400 || status == 429, "status " + status);
                if (status == 400) {
                    checked++;
                }
            }
            assertEquals(20, checked);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void rightPasswordsDontUseUpTheIpLimit() {
        server.send("POST", "/api/auth/register", REGISTER);
        // a class sharing one IP logs in a lot; only wrong passwords should count
        for (int i = 0; i < 15; i++) {
            assertEquals(200, server.send("POST", "/api/auth/login", LOGIN).statusCode());
        }
        assertEquals(401, server.send("POST", "/api/auth/login", WRONG).statusCode());
    }

    @Test
    void aBannedAccountIsOnlyToldAfterTheRightPassword() {
        server.send("POST", "/api/auth/register", REGISTER);
        server.clearCookies();
        TestDatabase.exec("UPDATE users SET banned_at = now(), ban_reason = 'spam'");
        HttpResponse<String> wrong = server.send("POST", "/api/auth/login", WRONG);
        assertEquals(401, wrong.statusCode());
        assertFalse(wrong.body().toLowerCase().contains("suspended"));
        assertEquals(403, server.send("POST", "/api/auth/login", LOGIN).statusCode());
    }

    @Test
    void anOldCookieStopsWorkingOnceBanned() {
        server.send("POST", "/api/auth/register", REGISTER);
        TestDatabase.exec("UPDATE users SET banned_at = now(), ban_reason = 'spam'");
        assertEquals(401, server.get("/api/auth/me").statusCode());
    }

    @Test
    void shortPasswordsAreRefused() {
        HttpResponse<String> response = server.send("POST", "/api/auth/register",
                "{\"email\":\"test@sru.edu\",\"username\":\"testuser\",\"password\":\"too short\"}");
        assertEquals(400, response.statusCode());
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM users"));
    }

    @Test
    void passwordsWithYourEmailOrUsernameInThemAreRefused() {
        // NIST SP 800-63B: block context-specific passwords
        HttpResponse<String> response = server.send("POST", "/api/auth/register",
                "{\"email\":\"test@sru.edu\",\"username\":\"testuser\",\"password\":\"simple test password\"}");
        assertEquals(400, response.statusCode());
    }

    @Test
    void takenEmailsAndUsernamesAre409() {
        server.send("POST", "/api/auth/register", REGISTER);
        server.clearCookies();
        assertEquals(409, server.send("POST", "/api/auth/register", REGISTER).statusCode());
    }

    @Test
    void behindHttpsTheCookieIsSecureAndHostPrefixed() {
        server.close();
        server = new ApiServer(true, auth(true)::register);
        String cookie = sessionCookie(server.send("POST", "/api/auth/register", REGISTER));
        assertTrue(cookie.startsWith("__Host-brainfeed_session="), cookie);
        assertTrue(cookie.contains("Secure"), cookie);
    }

    static final String DELETE_BODY = "{\"password\":\"" + PASSWORD + "\"}";
    static final String DELETE_WRONG = "{\"password\":\"not the right password\"}";

    @Test
    void deletingYourAccountNeedsYourPasswordAndEndsEverySession() {
        server.send("POST", "/api/auth/register", REGISTER);
        // a second browser signed in to the same account
        server.send("POST", "/api/auth/logout", null);
        HttpResponse<String> other = server.send("POST", "/api/auth/login", LOGIN);
        String otherCookie = sessionCookie(other).split(";")[0];
        server.clearCookies();
        server.send("POST", "/api/auth/login", LOGIN);
        assertEquals(2, TestDatabase.number("SELECT count(*) FROM sessions"));

        HttpResponse<String> deleted = server.send("DELETE", "/api/me/account", DELETE_BODY);

        assertEquals(204, deleted.statusCode(), deleted.body());
        assertTrue(sessionCookie(deleted).contains("Max-Age=0"), sessionCookie(deleted));
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM users"));
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM sessions"));
        assertEquals(401, server.get("/api/auth/me").statusCode());
        assertEquals(401, server.send(server.builder("/api/auth/me").header("Cookie", otherCookie).GET()).statusCode());
        // the account is really gone: logging in fails and the email can sign up again
        assertEquals(401, server.send("POST", "/api/auth/login", LOGIN).statusCode());
        assertEquals(201, server.send("POST", "/api/auth/register", REGISTER).statusCode());
    }

    @Test
    void aWrongOrMissingPasswordDeletesNothing() {
        server.send("POST", "/api/auth/register", REGISTER);
        HttpResponse<String> wrong = server.send("DELETE", "/api/me/account", DELETE_WRONG);
        // 403, not 401, so the page doesn't think the session ended
        assertEquals(403, wrong.statusCode());
        assertEquals(400, server.send("DELETE", "/api/me/account", "{}").statusCode());
        assertEquals(400, server.send("DELETE", "/api/me/account", null).statusCode());
        assertEquals(403, server.send("DELETE", "/api/me/account",
                "{\"password\":\"" + "x".repeat(PasswordPolicy.MAX_LENGTH + 1) + "\"}").statusCode());
        assertEquals(1, TestDatabase.number("SELECT count(*) FROM users"));
        assertEquals(200, server.get("/api/auth/me").statusCode());
    }

    @Test
    void deletingNeedsASessionAndOnlyEverDeletesYourOwnAccount() {
        assertEquals(401, server.send("DELETE", "/api/me/account", DELETE_BODY).statusCode());
        server.send("POST", "/api/auth/register", REGISTER);
        server.clearCookies();
        server.send("POST", "/api/auth/register",
                "{\"email\":\"other@sru.edu\",\"username\":\"otheruser\",\"password\":\"" + PASSWORD + "\"}");
        // there's no user id to send; a made-up field is refused rather than ignored
        assertEquals(400, server.send("DELETE", "/api/me/account",
                "{\"password\":\"" + PASSWORD + "\",\"userId\":1}").statusCode());
        assertEquals(204, server.send("DELETE", "/api/me/account", DELETE_BODY).statusCode());
        assertEquals("testuser", TestDatabase.text("SELECT string_agg(username, ',') FROM users"));
    }

    @Test
    void deletingFollowsTheCsrfRules() {
        server.send("POST", "/api/auth/register", REGISTER);
        HttpResponse<String> crossSite = server.send(server.builder("/api/me/account")
                .header("Content-Type", "application/json")
                .header("Origin", "https://evil.example")
                .method("DELETE", java.net.http.HttpRequest.BodyPublishers.ofString(DELETE_BODY)));
        assertEquals(403, crossSite.statusCode());
        HttpResponse<String> form = server.send(server.builder("/api/me/account")
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("Origin", ApiServer.ORIGIN)
                .method("DELETE", java.net.http.HttpRequest.BodyPublishers.ofString("password=" + PASSWORD)));
        assertEquals(415, form.statusCode());
        assertEquals(1, TestDatabase.number("SELECT count(*) FROM users"));
    }

    @Test
    void wrongDeletePasswordsShareTheLoginLimit() {
        // a stolen session mustn't give extra password guesses on top of the login form's 10
        server.send("POST", "/api/auth/register", REGISTER);
        for (int i = 0; i < 10; i++) {
            assertEquals(403, server.send("DELETE", "/api/me/account", DELETE_WRONG).statusCode());
        }
        assertEquals(429, server.send("DELETE", "/api/me/account", DELETE_WRONG).statusCode());
        assertEquals(429, server.send("DELETE", "/api/me/account", DELETE_BODY).statusCode());
        assertEquals(429, server.send("POST", "/api/auth/login", LOGIN).statusCode());
        assertEquals(1, TestDatabase.number("SELECT count(*) FROM users"));
    }

    @Test
    void wrongDeletePasswordsSentAllAtOnceStillOnlyGetTenGuesses() throws Exception {
        server.send("POST", "/api/auth/register", REGISTER);
        ExecutorService pool = Executors.newFixedThreadPool(30);
        try {
            List<Future<Integer>> results = new ArrayList<>();
            for (int i = 0; i < 30; i++) {
                results.add(pool.submit(() -> server.send("DELETE", "/api/me/account", DELETE_WRONG).statusCode()));
            }
            int checked = 0;
            for (Future<Integer> result : results) {
                int status = result.get();
                assertTrue(status == 403 || status == 429, "status " + status);
                checked += status == 403 ? 1 : 0;
            }
            assertEquals(10, checked);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void theOnlyAdminCantDeleteTheirAccount() {
        server.send("POST", "/api/auth/register", REGISTER);
        TestDatabase.exec("UPDATE users SET is_admin = true");
        HttpResponse<String> refused = server.send("DELETE", "/api/me/account", DELETE_BODY);
        assertEquals(409, refused.statusCode());
        assertTrue(server.json(refused).get("error").asText().contains("only admin"));
        assertEquals(200, server.get("/api/auth/me").statusCode());

        // with a second admin it works
        TestDatabase.addUser("otheradmin");
        TestDatabase.exec("UPDATE users SET is_admin = true");
        assertEquals(204, server.send("DELETE", "/api/me/account", DELETE_BODY).statusCode());
    }

    @Test
    void aMadeUpCookieIsJustNotLoggedIn() {
        HttpResponse<String> response = server.send(server.builder("/api/auth/me")
                .header("Cookie", "brainfeed_session=" + "a".repeat(43)).GET());
        assertEquals(401, response.statusCode());
    }

    // ---- Change password / change username (Account page) ----

    static final String NEW_PASSWORD = "brave otter sings loudly";

    static String changePassword(String current, String next) {
        return "{\"currentPassword\":\"" + current + "\",\"newPassword\":\"" + next + "\"}";
    }

    static String changeUsername(String username, String password) {
        return "{\"username\":\"" + username + "\",\"password\":\"" + password + "\"}";
    }

    @Test
    void changingYourPasswordNeedsTheOldOneAndSignsOutOtherDevices() {
        server.send("POST", "/api/auth/register", REGISTER);
        // a second browser signed in to the same account
        String otherCookie = sessionCookie(server.send("POST", "/api/auth/login", LOGIN)).split(";")[0];
        server.clearCookies();
        server.send("POST", "/api/auth/login", LOGIN);

        HttpResponse<String> changed = server.send("PUT", "/api/me/password", changePassword(PASSWORD, NEW_PASSWORD));

        assertEquals(204, changed.statusCode(), changed.body());
        // this browser got a fresh session and is still signed in; the other one is signed out
        assertTrue(sessionCookie(changed).startsWith("brainfeed_session="), sessionCookie(changed));
        assertEquals(200, server.get("/api/auth/me").statusCode());
        assertEquals(1, TestDatabase.number("SELECT count(*) FROM sessions"));
        server.clearCookies();
        assertEquals(401, server.send(server.builder("/api/auth/me").header("Cookie", otherCookie).GET()).statusCode());
        // the old password stops working and the new one works
        assertEquals(401, server.send("POST", "/api/auth/login", LOGIN).statusCode());
        assertEquals(200, server.send("POST", "/api/auth/login",
                "{\"email\":\"test@sru.edu\",\"password\":\"" + NEW_PASSWORD + "\"}").statusCode());
    }

    @Test
    void aBadPasswordChangeChangesNothing() {
        assertEquals(401, server.send("PUT", "/api/me/password", changePassword(PASSWORD, NEW_PASSWORD)).statusCode());
        server.send("POST", "/api/auth/register", REGISTER);
        // wrong current password: 403, not 401, so the page doesn't think the session ended
        assertEquals(403, server.send("PUT", "/api/me/password",
                changePassword("not the right password", NEW_PASSWORD)).statusCode());
        // missing fields, too short, same as before, or containing the username
        assertEquals(400, server.send("PUT", "/api/me/password", "{}").statusCode());
        assertEquals(400, server.send("PUT", "/api/me/password", changePassword("", NEW_PASSWORD)).statusCode());
        assertEquals(400, server.send("PUT", "/api/me/password", changePassword(PASSWORD, "short")).statusCode());
        assertEquals(400, server.send("PUT", "/api/me/password", changePassword(PASSWORD, PASSWORD)).statusCode());
        assertEquals(400, server.send("PUT", "/api/me/password",
                changePassword(PASSWORD, "testuser is my password")).statusCode());
        // made-up fields are refused, not ignored
        assertEquals(400, server.send("PUT", "/api/me/password",
                "{\"currentPassword\":\"" + PASSWORD + "\",\"newPassword\":\"" + NEW_PASSWORD + "\",\"userId\":2}").statusCode());
        // the old password still works
        server.clearCookies();
        assertEquals(200, server.send("POST", "/api/auth/login", LOGIN).statusCode());
    }

    @Test
    void wrongPasswordsWhenChangingItShareTheLoginLimit() {
        server.send("POST", "/api/auth/register", REGISTER);
        for (int i = 0; i < 10; i++) {
            assertEquals(403, server.send("PUT", "/api/me/password",
                    changePassword("not the right password", NEW_PASSWORD)).statusCode());
        }
        assertEquals(429, server.send("PUT", "/api/me/password", changePassword(PASSWORD, NEW_PASSWORD)).statusCode());
        assertEquals(429, server.send("PUT", "/api/me/username", changeUsername("newname", PASSWORD)).statusCode());
        assertEquals(429, server.send("POST", "/api/auth/login", LOGIN).statusCode());
    }

    @Test
    void changingYourUsernameNeedsYourPasswordAndReturnsTheNewName() {
        assertEquals(401, server.send("PUT", "/api/me/username", changeUsername("newname", PASSWORD)).statusCode());
        server.send("POST", "/api/auth/register", REGISTER);

        HttpResponse<String> changed = server.send("PUT", "/api/me/username", changeUsername("  new_name  ", PASSWORD));

        assertEquals(200, changed.statusCode(), changed.body());
        assertEquals("new_name", server.json(changed).get("user").get("username").asText());
        assertEquals("new_name", server.json(server.get("/api/auth/me")).get("user").get("username").asText());
        assertEquals("new_name", TestDatabase.text("SELECT username FROM users"));
        // changing only the capital letters of your own name is fine
        assertEquals(200, server.send("PUT", "/api/me/username", changeUsername("New_Name", PASSWORD)).statusCode());
    }

    @Test
    void aBadUsernameChangeChangesNothing() {
        server.send("POST", "/api/auth/register", REGISTER);
        server.clearCookies();
        server.send("POST", "/api/auth/register",
                "{\"email\":\"other@sru.edu\",\"username\":\"otheruser\",\"password\":\"" + PASSWORD + "\"}");

        assertEquals(403, server.send("PUT", "/api/me/username",
                changeUsername("newname", "not the right password")).statusCode());
        assertEquals(400, server.send("PUT", "/api/me/username", changeUsername("ab", PASSWORD)).statusCode());
        assertEquals(400, server.send("PUT", "/api/me/username", changeUsername("<script>", PASSWORD)).statusCode());
        assertEquals(400, server.send("PUT", "/api/me/username", changeUsername("newname", "")).statusCode());
        // taken, ignoring case
        HttpResponse<String> taken = server.send("PUT", "/api/me/username", changeUsername("TestUser", PASSWORD));
        assertEquals(409, taken.statusCode());
        assertTrue(server.json(taken).get("error").asText().contains("already taken"));
        assertEquals("otheruser,testuser", TestDatabase.text("SELECT string_agg(username, ',' ORDER BY username) FROM users"));
    }
}
