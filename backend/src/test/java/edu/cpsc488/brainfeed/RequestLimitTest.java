package edu.cpsc488.brainfeed;

import io.javalin.Javalin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

// RequestLimit over real HTTP with production's setup (App.configure). The test picks each
// request's IP and user with headers, which only this test server reads, so it can check IPv6
// /64s and the per-account limit without a database.
class RequestLimitTest {

    final RequestLimit reads = RequestLimit.perIp("test_reads_rate_limited", 5, "Too many requests.");
    final RequestLimit writes = RequestLimit.perIpAndUser("test_writes_rate_limited", 6, 3, "Slow down.");
    Javalin app;
    HttpClient client;

    @BeforeEach
    void start() {
        app = Javalin.create(config -> {
            App.configure(config, false, Set.of(ApiServer.ORIGIN));
            config.contextResolver.ip = ctx -> ctx.header("X-Test-Ip");
            config.routes.get("/read", ctx -> {
                reads.checkIp(ctx);
                ctx.result("ok");
            });
            config.routes.get("/write", ctx -> {
                String ipKey = writes.checkIp(ctx);
                writes.checkUser(ctx, ipKey, Long.parseLong(ctx.header("X-Test-User")));
                ctx.result("ok");
            });
        }).start(0);
        client = HttpClient.newHttpClient();
    }

    @AfterEach
    void stop() {
        client.close();
        app.stop();
    }

    int get(String path, String ip, long user) {
        return response(path, ip, user).statusCode();
    }

    HttpResponse<String> response(String path, String ip, long user) {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + app.port() + path))
                .header("X-Test-Ip", ip).header("X-Test-User", Long.toString(user)).build();
        try {
            return client.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    @Test
    void theLimitIsA429WithAPlainMessage() {
        for (int i = 0; i < 5; i++) {
            assertEquals(200, get("/read", "203.0.113.7", 1));
        }
        HttpResponse<String> refused = response("/read", "203.0.113.7", 1);
        assertEquals(429, refused.statusCode());
        assertEquals("{\"error\":\"Too many requests.\"}", refused.body());
        // someone else isn't affected
        assertEquals(200, get("/read", "203.0.113.8", 1));
    }

    @Test
    void ipv6AddressesInOneSlash64ShareTheLimit() {
        for (int i = 1; i <= 5; i++) {
            assertEquals(200, get("/read", "2001:db8:1:2::" + i, 1));
        }
        assertEquals(429, get("/read", "2001:db8:1:2::ffff", 1));
        assertEquals(200, get("/read", "2001:db8:1:3::1", 1));
    }

    @Test
    void oneAccountGoingTooFastDoesntUseUpItsNetworksAllowance() {
        for (int i = 0; i < 3; i++) {
            assertEquals(200, get("/write", "203.0.113.7", 1));
        }
        // refused by the account limit, which gives the IP its count back
        for (int i = 0; i < 10; i++) {
            assertEquals(429, get("/write", "203.0.113.7", 1));
        }
        // so the other 3 the IP has left are still there for another account on the same network
        for (int i = 0; i < 3; i++) {
            assertEquals(200, get("/write", "203.0.113.7", 2));
        }
        assertEquals(429, get("/write", "203.0.113.7", 3));
    }

    @Test
    void aBurstSentAtOnceCantOvershoot() throws Exception {
        List<Callable<Integer>> burst = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            burst.add(() -> get("/read", "198.51.100.1", 1));
        }
        int passed = 0;
        try (ExecutorService pool = Executors.newFixedThreadPool(20)) {
            for (Future<Integer> status : pool.invokeAll(burst)) {
                int code = status.get();
                assertTrue(code == 200 || code == 429);
                passed += code == 200 ? 1 : 0;
            }
        }
        assertEquals(5, passed);
    }
}
