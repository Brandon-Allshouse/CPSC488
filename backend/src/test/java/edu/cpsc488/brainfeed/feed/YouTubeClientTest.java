package edu.cpsc488.brainfeed.feed;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// Tests reading YouTube's responses. Nothing here calls the real YouTube API; the reply-reading
// tests use a server on localhost.
class YouTubeClientTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    // builds one search result the way YouTube sends it
    private static String item(String videoId, String title, String live, String publishedAt) {
        return """
                {"id": {"videoId": "%s"},
                 "snippet": {"title": "%s", "channelTitle": "Test Channel",
                             "liveBroadcastContent": "%s", "publishedAt": "%s"}}
                """.formatted(videoId, title, live, publishedAt);
    }

    private static List<Video> parse(String... items) throws Exception {
        JsonNode body = MAPPER.readTree("{\"items\": [" + String.join(",", items) + "]}");
        return YouTubeClient.parseResults(body, 3);
    }

    @Test
    void readsANormalVideo() throws Exception {
        List<Video> videos = parse(item("dQw4w9WgXcQ", "How Plants Grow", "none", "2026-01-15T10:00:00Z"));
        assertEquals(1, videos.size());
        Video video = videos.get(0);
        assertEquals("dQw4w9WgXcQ", video.youtubeId());
        assertEquals("How Plants Grow", video.title());
        assertEquals("Test Channel", video.channelTitle());
        assertEquals(3, video.topicId());
        assertEquals(2026, video.publishedAt().getYear());
    }

    @Test
    void skipsVideoIdsThatDontLookRight() throws Exception {
        // ids get put into the embed URL, so anything weird is thrown out
        List<Video> videos = parse(
                item("short", "Too short", "none", "2026-01-15T10:00:00Z"),
                item("abc/../defgh", "Has slashes", "none", "2026-01-15T10:00:00Z"),
                item("dQw4w9WgXcQ", "Fine", "none", "2026-01-15T10:00:00Z"));
        assertEquals(1, videos.size());
        assertEquals("Fine", videos.get(0).title());
    }

    @Test
    void skipsLiveStreamsAndPremieres() throws Exception {
        List<Video> videos = parse(
                item("aaaaaaaaaaa", "Live now", "live", "2026-01-15T10:00:00Z"),
                item("bbbbbbbbbbb", "Coming soon", "upcoming", "2026-01-15T10:00:00Z"));
        assertTrue(videos.isEmpty());
    }

    @Test
    void skipsVideosWithABadDate() throws Exception {
        assertTrue(parse(item("dQw4w9WgXcQ", "Bad date", "none", "yesterday")).isEmpty());
    }

    @Test
    void noItemsMeansNoVideos() throws Exception {
        assertTrue(YouTubeClient.parseResults(MAPPER.readTree("{}"), 1).isEmpty());
    }

    @Test
    void htmlCodesInTitlesAreTurnedBackIntoCharacters() {
        assertEquals("Don't \"panic\" <3 & relax", YouTubeClient.unescapeHtml("Don&#39;t &quot;panic&quot; &lt;3 &amp; relax"));
    }

    @Test
    void escapedAmpersandIsOnlyUnescapedOnce() {
        // "&amp;lt;" was a literal "&lt;" in the original title, not a "<"
        assertEquals("&lt;", YouTubeClient.unescapeHtml("&amp;lt;"));
    }

    @Test
    void cleanRemovesControlCharactersAndCutsLength() {
        assertEquals("line one  line two", YouTubeClient.clean("line one\n\tline two", 100));
        assertEquals("abc", YouTubeClient.clean("abcdef", 3));
    }

    @Test
    void longTitlesAreCapped() throws Exception {
        String longTitle = "a".repeat(YouTubeClient.MAX_TITLE + 50);
        Video video = parse(item("dQw4w9WgXcQ", longTitle, "none", "2026-01-15T10:00:00Z")).get(0);
        assertEquals(YouTubeClient.MAX_TITLE, video.title().length());
    }

    @Test
    void readsTheErrorReason() throws Exception {
        JsonNode body = MAPPER.readTree("{\"error\": {\"code\": 403, \"errors\": [{\"reason\": \"quotaExceeded\"}]}}");
        assertEquals("quotaExceeded", YouTubeClient.errorReason(body));
    }

    @Test
    void missingErrorReasonSaysUnknown() throws Exception {
        assertEquals("unknown", YouTubeClient.errorReason(MAPPER.readTree("{}")));
    }

    @Test
    void searchUrlEncodesTheQueryAndKey() {
        String url = YouTubeClient.searchUrl("cats & dogs", "key+with/odd=chars");
        assertTrue(url.contains("&q=cats+%26+dogs"), url);
        assertTrue(url.contains("&key=key%2Bwith%2Fodd%3Dchars"), url);
    }

    @Test
    void searchUrlAsksForSafeEmbeddableVideos() {
        String url = YouTubeClient.searchUrl("math", "test-key");
        assertTrue(url.contains("safeSearch=strict"));
        assertTrue(url.contains("videoEmbeddable=true"));
        assertFalse(url.contains(" "));
    }

    @Test
    void searchUrlAllowsLongVideosAndAnyCategory() {
        // Those two filters left "ISC2 CGRC" with 6 relevant results out of 45 (see searchUrl).
        String url = YouTubeClient.searchUrl("isc2 cgrc", "test-key");
        assertFalse(url.contains("videoDuration"), url);
        assertFalse(url.contains("videoCategoryId"), url);
    }

    @Test
    void durationsUrlAsksForAllTheIdsAtOnce() {
        String url = YouTubeClient.durationsUrl(List.of("video000001", "video000002"), "key+odd");
        assertTrue(url.contains("part=contentDetails"), url);
        assertTrue(url.contains("&id=video000001%2Cvideo000002"), url);
        assertTrue(url.contains("&key=key%2Bodd"), url);
    }

    @Test
    void readsVideoLengths() throws Exception {
        JsonNode body = MAPPER.readTree("""
                {"items": [
                  {"id": "video000001", "contentDetails": {"duration": "PT3M5S"}},
                  {"id": "video000002", "contentDetails": {"duration": "PT1H2M"}},
                  {"id": "video000003", "contentDetails": {"duration": "P0D"}}
                ]}""");
        assertEquals(java.util.Map.of("video000001", 185, "video000002", 3720, "video000003", 0),
                YouTubeClient.parseDurations(body));
    }

    @Test
    void lengthsThatLookWrongAreLeftOut() throws Exception {
        JsonNode body = MAPPER.readTree("""
                {"items": [
                  {"id": "not-an-id", "contentDetails": {"duration": "PT3M"}},
                  {"id": "video000002", "contentDetails": {"duration": "three minutes"}},
                  {"id": "video000003", "contentDetails": {"duration": "P2D"}},
                  {"id": "video000004", "contentDetails": {}},
                  {"id": "video000005", "contentDetails": {"duration": "-PT5M"}}
                ]}""");
        assertTrue(YouTubeClient.parseDurations(body).isEmpty());
    }

    @Test
    void readsTheDescriptionFromVideosList() throws Exception {
        JsonNode body = MAPPER.readTree("{\"items\": [{\"snippet\": {\"description\": \"Slopes of tangent lines.\\nSubscribe!\"}}]}");
        assertEquals("Slopes of tangent lines.\nSubscribe!", YouTubeClient.parseDescription(body).orElseThrow());
    }

    @Test
    void noDescriptionIsEmpty() throws Exception {
        assertTrue(YouTubeClient.parseDescription(MAPPER.readTree("{\"items\": []}")).isEmpty());
        assertTrue(YouTubeClient.parseDescription(MAPPER.readTree("{\"items\": [{\"snippet\": {\"description\": \"  \"}}]}")).isEmpty());
    }

    @Test
    void veryLongDescriptionsAreCut() throws Exception {
        String longText = "a".repeat(YouTubeClient.MAX_DESCRIPTION + 100);
        JsonNode body = MAPPER.readTree("{\"items\": [{\"snippet\": {\"description\": \"" + longText + "\"}}]}");
        assertEquals(YouTubeClient.MAX_DESCRIPTION, YouTubeClient.parseDescription(body).orElseThrow().length());
    }

    @Test
    void cuttingNeverSplitsAnEmoji() {
        // the emoji is two Java chars; half of one would be a broken character in the database
        assertEquals("ab", YouTubeClient.cut("ab😀", 3));
        assertEquals("ab😀", YouTubeClient.cut("ab😀cd", 4));
        assertEquals("abc", YouTubeClient.cut("abc", 3));
    }

    @Test
    void aNormalReplyIsRead() throws Exception {
        assertTrue(YouTubeClient.readBody(200, "{\"items\": []}").has("items"));
    }

    @Test
    void anErrorStatusBecomesAnIOExceptionWithTheReason() {
        IOException e = assertThrows(IOException.class, () -> YouTubeClient.readBody(403,
                "{\"error\": {\"errors\": [{\"reason\": \"quotaExceeded\"}]}}"));
        assertEquals("YouTube returned HTTP 403 (quotaExceeded)", e.getMessage());
    }

    @Test
    void aReplyThatIsntJsonDoesntEndUpInTheLog() {
        // e.g. a proxy's HTML error page; the parser's own message would quote part of it
        IOException e = assertThrows(IOException.class, () -> YouTubeClient.readBody(502,
                "<html><body>Bad gateway secret-page-text</body></html>"));
        assertEquals("YouTube sent back something that isn't JSON (HTTP 502)", e.getMessage());
        assertFalse(e.getMessage().contains("secret-page-text"));
    }

    @Test
    void anEmptyReplyIsAnError() {
        assertThrows(IOException.class, () -> YouTubeClient.readBody(200, ""));
        assertThrows(IOException.class, () -> YouTubeClient.readBody(200, null));
    }

    @Test
    void badIdsNeverReachYouTube() throws Exception {
        // checked before any request is built, so this runs without a network or a real key
        YouTubeClient client = new YouTubeClient("test-key");
        for (String bad : new String[] {null, "", "short", "dQw4w9WgXcQ&key=x", "../../videos", "dQw4w9WgXc "}) {
            assertTrue(client.description(bad).isEmpty(), String.valueOf(bad));
        }
    }

    @Test
    void theKeyIsOnlyEverAQueryParameterOfGoogleApis() {
        // a key with URL characters in it can't add parameters or change the host
        String key = "k&q=x#/@evil.example";
        for (String url : List.of(YouTubeClient.searchUrl("black holes", key),
                YouTubeClient.videosUrl("dQw4w9WgXcQ", key),
                YouTubeClient.durationsUrl(List.of("dQw4w9WgXcQ"), key))) {
            assertTrue(url.startsWith("https://www.googleapis.com/youtube/v3/"), url);
            assertTrue(url.endsWith("&key=k%26q%3Dx%23%2F%40evil.example"), url);
            assertEquals("www.googleapis.com", java.net.URI.create(url).getHost());
        }
    }

    @Test
    void aTopicNameCantChangeTheSearchHostOrParameters() {
        String url = YouTubeClient.searchUrl("x&key=stolen#@evil.example/", "test-key");
        assertEquals("www.googleapis.com", java.net.URI.create(url).getHost());
        assertTrue(url.contains("&q=x%26key%3Dstolen%23%40evil.example%2F&key=test-key"), url);
    }

    @Test
    void videosUrlOnlyAsksForTheDescription() {
        String url = YouTubeClient.videosUrl("dQw4w9WgXcQ", "test-key");
        assertTrue(url.startsWith("https://www.googleapis.com/youtube/v3/videos?part=snippet&id=dQw4w9WgXcQ"), url);
        assertTrue(url.contains("&fields=items%28snippet%28description%29%29"), url);
        assertFalse(url.contains(" "));
    }

    // --- reading the reply: a local server stands in for YouTube ---

    // A local HTTP server on a free port, so the size and time limits are tested on a real connection.
    private static HttpServer server(com.sun.net.httpserver.HttpHandler handler) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", handler);
        server.setExecutor(Executors.newCachedThreadPool());
        server.start();
        return server;
    }

    // One GET through YouTubeClient.send, which enforces the size cap and the timeout.
    private static HttpResponse<String> fetch(HttpServer server, long maxBytes, Duration timeout) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/")).GET().build();
        return YouTubeClient.send(HttpClient.newHttpClient(), request, maxBytes, timeout);
    }

    @Test
    void aSmallReplyIsReadWhole() throws Exception {
        HttpServer server = server(exchange -> {
            byte[] body = "{\"items\": []}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        try {
            HttpResponse<String> reply = fetch(server, 1000, Duration.ofSeconds(5));
            assertEquals(200, reply.statusCode());
            assertEquals("{\"items\": []}", reply.body());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void aReplyOverTheSizeCapIsRefused() throws Exception {
        HttpServer server = server(exchange -> {
            exchange.sendResponseHeaders(200, 0);
            exchange.getResponseBody().write(new byte[50_000]);
            exchange.close();
        });
        try {
            IOException e = assertThrows(IOException.class, () -> fetch(server, 10_000, Duration.ofSeconds(5)));
            assertFalse(e.getMessage().contains("127.0.0.1"), e.getMessage());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void aReplyThatStallsHalfwayTimesOut() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        HttpServer server = server(exchange -> {
            // the headers and a first piece arrive, then nothing
            exchange.sendResponseHeaders(200, 0);
            exchange.getResponseBody().write("{\"items\": [".getBytes(StandardCharsets.UTF_8));
            exchange.getResponseBody().flush();
            try {
                release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            exchange.close();
        });
        try {
            long start = System.nanoTime();
            IOException e = assertThrows(IOException.class, () -> fetch(server, 10_000, Duration.ofMillis(300)));
            assertEquals("YouTube took too long to answer", e.getMessage());
            assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(5));
        } finally {
            release.countDown();
            server.stop(0);
        }
    }
}
