package edu.cpsc488.brainfeed;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.javalin.Javalin;
import io.javalin.config.RoutesConfig;

import java.net.CookieManager;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Set;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A real server for API tests, set up with {@link App#configure} like production (security
 * headers, CSRF check, body size cap, strict JSON, safe errors), plus the routes a test adds.
 * Requests go over real HTTP, and the client keeps cookies like a browser, so a login carries
 * over to later requests.
 */
public final class ApiServer implements AutoCloseable {

    public static final String ORIGIN = "http://localhost:5173";

    private final Javalin app;
    private final CookieManager cookies = new CookieManager();
    private final HttpClient client;
    private final ObjectMapper mapper = new ObjectMapper();

    /**
     * Starts Javalin on a free port with the app's real security setup (App.configure) and only the
     * routes the test registers. The client keeps cookies, so a login carries over like in a browser.
     */
    public ApiServer(boolean https, Consumer<RoutesConfig> routes) {
        app = Javalin.create(config -> {
            App.configure(config, https, Set.of(ORIGIN));
            routes.accept(config.routes);
        }).start(0);
        client = HttpClient.newBuilder().cookieHandler(cookies).build();
    }

    public ApiServer(Consumer<RoutesConfig> routes) {
        this(false, routes);
    }

    public HttpResponse<String> get(String path) {
        return send(builder(path).GET());
    }

    /** A JSON POST/PUT/DELETE from our own frontend (right Content-Type and Origin). */
    public HttpResponse<String> send(String method, String path, String json) {
        return send(builder(path)
                .header("Content-Type", "application/json")
                .header("Origin", ORIGIN)
                .method(method, json == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(json)));
    }

    /** Sends any request as-is, so tests can leave out the Origin or Content-Type on purpose. */
    public HttpResponse<String> send(HttpRequest.Builder request) {
        try {
            return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public HttpRequest.Builder builder(String path) {
        return HttpRequest.newBuilder(URI.create("http://localhost:" + app.port() + path));
    }

    /** The response body parsed as JSON. */
    public JsonNode json(HttpResponse<String> response) {
        try {
            return mapper.readTree(response.body());
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    /** What a burst got back, counted by status ("401×599, 429×1"), for failure messages. */
    public static String statuses(int[] byStatus) {
        StringBuilder out = new StringBuilder();
        for (int status = 0; status < byStatus.length; status++) {
            if (byStatus[status] > 0) {
                out.append(out.isEmpty() ? "" : ", ").append(status).append('×').append(byStatus[status]);
            }
        }
        return out.toString();
    }

    /**
     * Checks a burst of GETs against a per-minute limit: never more than {@code limit} got past it,
     * everything else was a 429, and nothing else came back. The JDK client quietly sends a GET
     * again when the server drops a pooled connection before answering (it only does this for GET
     * and HEAD), and the server may already have counted the first copy, so on a busy CI runner one
     * or two requests can be counted twice and end up as 429s. That's the client sending more
     * requests, not the limit being wrong: exact counting under parallel load is tested without
     * HTTP in LoginRateLimiterTest. Bursts of writes aren't resent and stay exact.
     *
     * @param through the status a request that got past the limit gets (200, or 400/401 for junk)
     */
    public static void assertGetBurstLimited(int[] byStatus, int through, int limit, int sent, String what) {
        String got = what + ": " + statuses(byStatus);
        assertEquals(sent, byStatus[through] + byStatus[429], got);
        assertTrue(byStatus[through] <= limit, got);
        assertTrue(byStatus[through] >= limit - RESENT_GETS, got);
    }

    /** How many GETs in one burst the client may resend (see assertGetBurstLimited). */
    static final int RESENT_GETS = 2;

    /** Forgets cookies, like a different browser. */
    public void clearCookies() {
        cookies.getCookieStore().removeAll();
    }

    @Override
    public void close() {
        client.close();
        app.stop();
    }
}
