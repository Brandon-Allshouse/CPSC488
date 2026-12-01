package edu.cpsc488.brainfeed.admin;

import com.fasterxml.jackson.databind.JsonNode;
import edu.cpsc488.brainfeed.ApiServer;
import edu.cpsc488.brainfeed.auth.AuthController;
import edu.cpsc488.brainfeed.auth.PasswordHasher;
import edu.cpsc488.brainfeed.auth.PasswordPolicy;
import edu.cpsc488.brainfeed.auth.SecurityLog;
import edu.cpsc488.brainfeed.auth.SecurityLogFile;
import edu.cpsc488.brainfeed.auth.SessionRepository;
import edu.cpsc488.brainfeed.auth.TestMfa;
import edu.cpsc488.brainfeed.auth.UserRepository;
import edu.cpsc488.brainfeed.db.TestDatabase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

// API test for GET /api/admin/security-log: real routes (App.configure), real database, a real log
// file in a temp folder. Checks who can read it and that what users send can't forge entries.
class SecurityLogApiTest {

    @TempDir
    Path folder;

    ApiServer server;
    UserRepository users;

    @BeforeEach
    void setUp() {
        TestDatabase.reset();
        var data = TestDatabase.get();
        users = new UserRepository(data);
        AuthController auth = new AuthController(users,
                new SessionRepository(data, Duration.ofDays(7), Duration.ofHours(24)),
                new PasswordHasher(new byte[32], 2), new PasswordPolicy(password -> false), TestMfa.service(data), false);
        SecurityLogFile file = new SecurityLogFile(folder.resolve("security.log"), 1_000_000);
        // SecurityLog is static, like in App; undone in stop() so other tests don't write here
        SecurityLog.writeTo(file);
        server = new ApiServer(routes -> {
            auth.register(routes);
            new AdminController(new AdminRepository(data), auth, file).register(routes);
        });
    }

    @AfterEach
    void stop() {
        SecurityLog.writeTo(null);
        server.close();
    }

    private void signUp(String username) {
        server.send("POST", "/api/auth/register",
                "{\"email\":\"" + username + "@sru.edu\",\"username\":\"" + username + "\",\"password\":\"quiet lemon river walk\"}");
    }

    private long signUpAsAdmin() {
        signUp("testadmin");
        long id = TestDatabase.number("SELECT id FROM users WHERE username = 'testadmin'");
        TestDatabase.makeAdmin(id);
        return id;
    }

    private JsonNode events(String query) {
        HttpResponse<String> response = server.get("/api/admin/security-log" + query);
        assertEquals(200, response.statusCode(), response.body());
        return server.json(response).get("events");
    }

    @Test
    void guestsAndRegularUsersCantReadIt() {
        assertEquals(401, server.get("/api/admin/security-log").statusCode());
        signUp("testuser");
        assertEquals(403, server.get("/api/admin/security-log").statusCode());
    }

    @Test
    void aRefusedLookShowsUpForTheAdmin() {
        signUp("testuser");
        long userId = TestDatabase.number("SELECT id FROM users WHERE username = 'testuser'");
        server.get("/api/admin/security-log");
        server.clearCookies();

        signUpAsAdmin();
        JsonNode newest = null;
        for (JsonNode event : events("")) {
            if (event.get("event").asText().equals("admin_access")) {
                newest = event;
                break;
            }
        }
        assertTrue(newest != null, "the refused admin access is logged");
        assertEquals("failure", newest.get("outcome").asText());
        assertEquals(String.valueOf(userId), newest.get("user").asText());
        assertEquals("not an admin", newest.get("detail").asText());
    }

    @Test
    void anAdminRefusedForHavingNoTwoStepIsLogged() {
        signUp("testadmin");
        long id = TestDatabase.number("SELECT id FROM users WHERE username = 'testadmin'");
        TestDatabase.makeAdminWithoutTwoStep(id);
        assertEquals(403, server.get("/api/admin/security-log").statusCode());

        TestDatabase.makeAdmin(id);
        JsonNode refused = null;
        for (JsonNode event : events("")) {
            if (event.get("event").asText().equals("admin_access")) {
                refused = event;
                break;
            }
        }
        assertTrue(refused != null, "the refused admin access is logged");
        assertEquals("failure", refused.get("outcome").asText());
        assertEquals(String.valueOf(id), refused.get("user").asText());
        assertEquals("two-step verification off", refused.get("detail").asText());
    }

    @Test
    void newestComesFirstAndLimitIsKept() {
        signUp("testuser1");
        server.clearCookies();
        signUp("testuser2");
        server.clearCookies();
        signUpAsAdmin();

        JsonNode all = events("");
        assertEquals("register", all.get(0).get("event").asText());
        assertEquals(3, all.size(), "three sign ups");
        long adminId = TestDatabase.number("SELECT id FROM users WHERE username = 'testadmin'");
        assertEquals(String.valueOf(adminId), all.get(0).get("user").asText());

        assertEquals(2, events("?limit=2").size());
    }

    @Test
    void badLimitsAreA400NotA500() {
        signUpAsAdmin();
        for (String bad : new String[]{"0", "-1", "abc", "1e3"}) {
            assertEquals(400, server.get("/api/admin/security-log?limit=" + bad).statusCode(), bad);
        }
    }

    @Test
    void aHostileOriginCantAddFakeEntriesOrColumns() {
        // The blocked-request entry includes the Origin header, which an attacker picks. A tab
        // would add a column and a quote could break the line; both must be cleaned out.
        server.send(server.builder("/api/auth/logout")
                .header("Content-Type", "application/json")
                .header("Origin", "http://evil.example\tsuccess\t1\t\"x")
                .POST(HttpRequest.BodyPublishers.ofString("{}")));
        signUpAsAdmin();

        List<JsonNode> blocked = new ArrayList<>();
        events("").forEach(event -> {
            if (event.get("event").asText().equals("cross_site_write")) {
                blocked.add(event);
            }
        });
        assertEquals(1, blocked.size());
        JsonNode entry = blocked.get(0);
        assertEquals("failure", entry.get("outcome").asText());
        assertEquals("-", entry.get("user").asText());
        String detail = entry.get("detail").asText();
        assertFalse(detail.contains("\t"), detail);
        assertFalse(detail.contains("\""), detail);
        assertTrue(detail.startsWith("origin http://evil.example_success_1__x"), detail);
    }

    @Test
    void noLogFileMeansAnEmptyList() {
        server.close();
        var data = TestDatabase.get();
        AuthController auth = new AuthController(users,
                new SessionRepository(data, Duration.ofDays(7), Duration.ofHours(24)),
                new PasswordHasher(new byte[32], 2), new PasswordPolicy(password -> false), TestMfa.service(data), false);
        server = new ApiServer(routes -> {
            auth.register(routes);
            new AdminController(new AdminRepository(data), auth).register(routes);
        });
        signUpAsAdmin();
        assertEquals(0, events("").size());
    }
}
