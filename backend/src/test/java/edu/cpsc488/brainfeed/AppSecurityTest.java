package edu.cpsc488.brainfeed;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

// The protections every route gets from App.configure (SECURITY.md, "Injection and web security").
class AppSecurityTest {

    // The smallest JSON body the echo route can parse, for the body-handling checks.
    record Body(String name) {
    }

    private ApiServer server;

    // A server with a few throwaway routes: one that works, one that echoes a body, one that
    // crashes with internals in the message and one whose database is down.
    private ApiServer start(boolean https) {
        server = new ApiServer(https, routes -> {
            routes.get("/api/ok", ctx -> ctx.json(Map.of("ok", true)));
            routes.post("/api/echo", ctx -> ctx.json(RequestBodies.parse(ctx, Body.class)));
            routes.get("/api/boom", ctx -> {
                throw new IllegalStateException("SELECT secret FROM internals");
            });
            // what a repository throws when the pool can't get a connection
            routes.get("/api/db-down", ctx -> {
                throw new RuntimeException(new java.sql.SQLTransientConnectionException(
                        "brainfeed - Connection is not available, request timed out after 5000ms (db:5432)"));
            });
        });
        return server;
    }

    @AfterEach
    void stop() {
        server.close();
    }

    @Test
    void everyResponseHasTheSecurityHeaders() {
        HttpResponse<String> response = start(false).get("/api/ok");
        assertEquals("default-src 'none'; frame-ancestors 'none'", response.headers().firstValue("Content-Security-Policy").orElse(""));
        assertEquals("nosniff", response.headers().firstValue("X-Content-Type-Options").orElse(""));
        assertEquals("DENY", response.headers().firstValue("X-Frame-Options").orElse(""));
        assertEquals("no-referrer", response.headers().firstValue("Referrer-Policy").orElse(""));
        assertEquals("no-store", response.headers().firstValue("Cache-Control").orElse(""));
        assertEquals("same-origin", response.headers().firstValue("Cross-Origin-Resource-Policy").orElse(""));
        // no server name or version for attackers
        assertTrue(response.headers().firstValue("Server").isEmpty());
        // HSTS only makes sense over HTTPS
        assertTrue(response.headers().firstValue("Strict-Transport-Security").isEmpty());
    }

    @Test
    void hstsIsSentBehindHttps() {
        assertTrue(start(true).get("/api/ok").headers().firstValue("Strict-Transport-Security").orElse("").contains("max-age=31536000"));
    }

    @Test
    void headersAreThereOnErrorsToo() {
        HttpResponse<String> response = start(false).get("/api/no-such-route");
        assertEquals(404, response.statusCode());
        assertEquals("nosniff", response.headers().firstValue("X-Content-Type-Options").orElse(""));
    }

    @Test
    void writesMustBeJson() {
        // a plain HTML form on another site can only send form or text bodies
        HttpResponse<String> response = start(false).send(server.builder("/api/echo")
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString("name=x")));
        assertEquals(415, response.statusCode());
        assertEquals(415, server.send(server.builder("/api/echo").POST(HttpRequest.BodyPublishers.ofString("{}"))).statusCode());
    }

    @Test
    void writesFromAnotherSiteAreBlocked() {
        HttpResponse<String> response = start(false).send(server.builder("/api/echo")
                .header("Content-Type", "application/json")
                .header("Origin", "https://evil.example")
                .POST(HttpRequest.BodyPublishers.ofString("{\"name\":\"x\"}")));
        assertEquals(403, response.statusCode());
        assertEquals("Cross-site request blocked.", server.json(response).get("error").asText());
    }

    @Test
    void writesFromOurFrontendOrWithNoOriginWork() {
        assertEquals(200, start(false).send("POST", "/api/echo", "{\"name\":\"x\"}").statusCode());
        HttpResponse<String> noOrigin = server.send(server.builder("/api/echo")
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"name\":\"x\"}")));
        assertEquals(200, noOrigin.statusCode());
    }

    @Test
    void unknownFieldsAndBrokenJsonAre400WithoutParserDetails() {
        start(false);
        HttpResponse<String> extra = server.send("POST", "/api/echo", "{\"name\":\"x\",\"admin\":true}");
        assertEquals(400, extra.statusCode());
        assertFalse(extra.body().contains("admin"));
        HttpResponse<String> broken = server.send("POST", "/api/echo", "{\"name\":");
        assertEquals(400, broken.statusCode());
        assertFalse(broken.body().toLowerCase().contains("jackson"));
    }

    @Test
    void aFieldSentTwiceIsRefused() {
        start(false);
        // which copy wins would be up to the parser, so neither is trusted
        HttpResponse<String> response = server.send("POST", "/api/echo", "{\"name\":\"testuser\",\"name\":\"admin\"}");
        assertEquals(400, response.statusCode());
        assertFalse(response.body().contains("admin"));
        assertEquals(200, server.send("POST", "/api/echo", "{\"name\":\"testuser\"}").statusCode());
    }

    @Test
    void anythingAfterTheJsonIsRefused() {
        start(false);
        // the parser would otherwise read the first object and quietly ignore the second
        HttpResponse<String> response = server.send("POST", "/api/echo", "{\"name\":\"testuser\"}{\"name\":\"admin\"}");
        assertEquals(400, response.statusCode());
        assertFalse(response.body().contains("admin"));
    }

    @Test
    void hugeBodiesAreRefused() {
        start(false);
        String big = "{\"name\":\"" + "a".repeat(20_000) + "\"}";
        HttpResponse<String> response = server.send("POST", "/api/echo", big);
        // 413 from Jetty, or 400 when RequestBodies turns the unreadable body into its usual error
        assertTrue(response.statusCode() == 413 || response.statusCode() == 400, "status " + response.statusCode());
        assertFalse(response.body().contains("aaaa"));
    }

    @Test
    void hugeBodiesWithNoContentLengthAreRefusedToo() {
        start(false);
        byte[] big = ("{\"name\":\"" + "a".repeat(20_000) + "\"}").getBytes(StandardCharsets.UTF_8);
        // a body of unknown length is sent chunked, so the size cap can't rely on Content-Length
        HttpResponse<String> response = server.send(server.builder("/api/echo")
                .header("Content-Type", "application/json")
                .header("Origin", ApiServer.ORIGIN)
                .POST(HttpRequest.BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(big))));
        assertTrue(response.statusCode() == 413 || response.statusCode() == 400, "status " + response.statusCode());
        assertFalse(response.body().contains("aaaa"));
    }

    @Test
    void bugsGiveAGenericMessageWithNoInternals() {
        HttpResponse<String> response = start(false).get("/api/boom");
        assertEquals(500, response.statusCode());
        assertEquals("Something went wrong on our end.", server.json(response).get("error").asText());
        assertFalse(response.body().contains("SELECT"));
        assertFalse(response.body().contains("IllegalStateException"));
    }

    @Test
    void aDatabaseOutageIsA503WithAPlainMessage() {
        HttpResponse<String> response = start(false).get("/api/db-down");
        assertEquals(503, response.statusCode());
        assertEquals(App.DATABASE_DOWN, server.json(response).get("error").asText());
        // no host, port or pool details
        assertFalse(response.body().contains("5432"));
        assertFalse(response.body().contains("Connection"));
    }
}
