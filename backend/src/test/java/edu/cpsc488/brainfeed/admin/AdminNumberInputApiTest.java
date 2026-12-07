package edu.cpsc488.brainfeed.admin;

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

import static org.junit.jupiter.api.Assertions.assertEquals;

// Letters and other junk where the admin routes expect a number, sent over real HTTP: each one is a
// 400 with a plain message the admin page can show, never a 500 or a stack trace.
class AdminNumberInputApiTest {

    static final String REASON = "{\"reason\":\"Spam\"}";

    // URL-encoded where needed: a space, Arabic-Indic five, a full-width one.
    static final String[] NOT_IDS = {
            "abc", "1.5", "-1", "0", "+5", "1e3", "0x10", "NaN", "Infinity",
            "99999999999999999999", "%20", "%205", "5%20", "%D9%A5", "%EF%BC%91", "1,000"
    };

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
            new AdminController(new AdminRepository(data), auth).register(routes);
        });
        server.send("POST", "/api/auth/register",
                "{\"email\":\"admin@sru.edu\",\"username\":\"testadmin\",\"password\":\"quiet lemon river walk\"}");
        TestDatabase.makeAdmin(TestDatabase.number("SELECT id FROM users WHERE username = 'testadmin'"));
    }

    @AfterEach
    void stop() {
        server.close();
    }

    // A 400 with our own plain message, not a stack trace or a parser error.
    private void assertPlain400(HttpResponse<String> response, String message, String input) {
        assertEquals(400, response.statusCode(), input + ": " + response.body());
        assertEquals(message, server.json(response).get("error").asText(), input);
    }

    @Test
    void userIdsThatArentNumbersAreA400() {
        for (String bad : NOT_IDS) {
            assertPlain400(server.send("PUT", "/api/admin/users/" + bad + "/ban", REASON), "Invalid user id.", bad);
            assertPlain400(server.send("DELETE", "/api/admin/users/" + bad + "/ban", null), "Invalid user id.", bad);
        }
    }

    @Test
    void topicIdsThatArentNumbersAreA400() {
        // 2147483648 is one past the largest Postgres integer, so it can't be a topic id either
        String[] bad = append(NOT_IDS, "2147483648");
        for (String id : bad) {
            assertPlain400(server.send("DELETE", "/api/admin/topics/" + id, REASON), "Invalid topic id.", id);
            assertPlain400(server.send("POST", "/api/admin/readings/" + id + "/refresh", null), "Invalid topic id.", id);
            assertPlain400(server.send("PUT", "/api/admin/readings/" + id + "/hidden", REASON), "Invalid topic id.", id);
            assertPlain400(server.send("DELETE", "/api/admin/readings/" + id + "/hidden", null), "Invalid topic id.", id);
            assertPlain400(server.send("PUT", "/api/admin/readings/" + id + "/picture-hidden?source=wikipedia", REASON),
                    "Invalid topic id.", id);
        }
    }

    @Test
    void hiddenPictureIdsThatArentNumbersAreA400() {
        for (String bad : NOT_IDS) {
            assertPlain400(server.send("DELETE", "/api/admin/blocked-pictures/" + bad, null), "Invalid picture id.", bad);
        }
        assertEquals(404, server.send("DELETE", "/api/admin/blocked-pictures/999999", null).statusCode());
    }

    @Test
    void aVideoTopicFilterThatIsntATopicIdIsA400() {
        // Read with NumberInput like ?page=, which ignores spaces around the number, so " 5" (and
        // "+5", which a query string reads as " 5") are the topic 5, not an error.
        for (String bad : new String[]{"abc", "1.5", "-1", "0", "1e3", "0x10", "NaN", "Infinity", "%2B5",
                "99999999999999999999", "2147483648", "%D9%A5", "%EF%BC%91", "1,000", "1%20OR%201%3D1"}) {
            assertPlain400(server.get("/api/admin/videos?topic=" + bad), AdminController.BAD_TOPIC, bad);
        }
        assertEquals(200, server.get("/api/admin/videos?topic=").statusCode());
        assertEquals(200, server.get("/api/admin/videos?topic=%20").statusCode());
        assertEquals(200, server.get("/api/admin/videos?topic=2147483647").statusCode());
    }

    @Test
    void aRealButUnknownIdIsStillA404() {
        // the same ids written properly get past the number check
        assertEquals(404, server.send("DELETE", "/api/admin/users/999999/ban", null).statusCode());
        assertEquals(404, server.send("POST", "/api/admin/readings/2147483647/refresh", null).statusCode());
    }

    @Test
    void securityLogLimitThatIsntANumberIsA400() {
        // %2B is a plus sign; a bare + in a query string means a space, so "+5" would be " 5", which is 5
        for (String bad : new String[]{"abc", "1.5", "-1", "0", "000", "%2B5", "1e3", "NaN", "%20%205x", "%D9%A5"}) {
            assertPlain400(server.get("/api/admin/security-log?limit=" + bad),
                    "limit must be a whole number from 1 to 500.", bad);
        }
    }

    @Test
    void aHugeOrPaddedLimitIsReadNotRefused() {
        // more than the page can show just means the most it shows
        assertEquals(200, server.get("/api/admin/security-log?limit=99999999999999999999").statusCode());
        assertEquals(200, server.get("/api/admin/security-log?limit=007").statusCode());
        assertEquals(200, server.get("/api/admin/security-log?limit=").statusCode());
    }

    @Test
    void aReasonThatIsntTextIsA400() {
        // the body is checked before the user is looked up, so the id needn't exist
        for (String body : new String[]{"{\"reason\":[1]}", "{\"reason\":{\"a\":1}}", "{\"reason\":", "{\"reason\":NaN}"}) {
            HttpResponse<String> response = server.send("PUT", "/api/admin/users/999999/ban", body);
            assertEquals(400, response.statusCode(), body);
        }
    }

    private static String[] append(String[] values, String extra) {
        String[] out = java.util.Arrays.copyOf(values, values.length + 1);
        out[values.length] = extra;
        return out;
    }
}
