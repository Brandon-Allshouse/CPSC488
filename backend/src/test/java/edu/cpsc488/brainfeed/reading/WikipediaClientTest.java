package edu.cpsc488.brainfeed.reading;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Optional;
import java.util.zip.GZIPOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// Finding a topic's Wikipedia article with a fake HTTP transport: right page, safe URLs, polite pacing.
class WikipediaClientTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String LONG_TEXT = "Calculus is the branch of mathematics that studies continuous change. "
            + "It has two main parts, differential calculus and integral calculus.";

    /** Answers each request with the next queued reply and remembers what was asked. */
    static class FakeTransport implements WikipediaClient.Transport {
        final Deque<WikipediaClient.Reply> replies = new ArrayDeque<>();
        final List<URI> asked = new ArrayList<>();

        FakeTransport reply(String json) {
            replies.add(new WikipediaClient.Reply(200, null, json));
            return this;
        }

        @Override
        public WikipediaClient.Reply get(URI uri) {
            asked.add(uri);
            return replies.removeFirst();
        }
    }

    // One page in the shape Wikipedia's query API returns (formatversion=2).
    static String page(int index, long pageId, String title, String extract) {
        return """
                {"pageid": %d, "ns": 0, "title": "%s", "index": %d, "extract": "%s"}""".formatted(pageId, title, index, extract);
    }

    static String pages(String... pages) {
        return "{\"batchcomplete\": true, \"query\": {\"pages\": [" + String.join(",", pages) + "]}}";
    }

    static JsonNode json(String text) throws IOException {
        return MAPPER.readTree(text);
    }

    static String param(URI uri, String name) {
        for (String pair : uri.getRawQuery().split("&")) {
            String[] kv = pair.split("=", 2);
            if (kv[0].equals(name)) {
                return URLDecoder.decode(kv[1], StandardCharsets.UTF_8);
            }
        }
        return null;
    }

    @Test
    void alwaysAsksEnglishWikipediaOverHttps() {
        for (URI uri : List.of(WikipediaClient.titleUri("Calculus"), WikipediaClient.searchUri("Calculus Math"))) {
            assertEquals("https", uri.getScheme());
            assertEquals("en.wikipedia.org", uri.getHost());
            assertEquals("/w/api.php", uri.getPath());
            assertEquals("1", param(uri, "explaintext"));
            assertEquals("5", param(uri, "maxlag"));
        }
    }

    @Test
    void topicNamesCantChangeTheHostOrAddParameters() {
        URI uri = WikipediaClient.searchUri("x&action=delete#@evil.example.com/");
        assertEquals("en.wikipedia.org", uri.getHost());
        assertEquals("x&action=delete#@evil.example.com/", param(uri, "gsrsearch"));
        assertEquals("query", param(uri, "action"));
        assertEquals(null, uri.getFragment());
    }

    @Test
    void titleLookupAlsoTriesSentenceCase() {
        assertEquals("\u001FFirst Aid\u001FFirst aid", param(WikipediaClient.titleUri("First Aid"), "titles"));
        assertEquals("Calculus", param(WikipediaClient.titleUri("Calculus"), "titles"));
        assertEquals("1", param(WikipediaClient.titleUri("Calculus"), "redirects"));
    }

    @Test
    void exactTitleSkipsMissingAndDisambiguationPages() throws IOException {
        String body = pages(
                "{\"ns\": 0, \"title\": \"First Aid\", \"missing\": true}",
                "{\"pageid\": 9, \"ns\": 0, \"title\": \"Art\", \"pageprops\": {\"disambiguation\": \"\"}, \"extract\": \"" + LONG_TEXT + "\"}",
                page(0, 42, "First aid", LONG_TEXT));
        Optional<WikipediaClient.Article> found = WikipediaClient.exactTitle(json(body), "First Aid");
        assertEquals(42, found.orElseThrow().pageId());
        assertEquals("First aid", found.get().title());
    }

    @Test
    void exactTitlePrefersTheSpellingAskedFor() throws IOException {
        // two different articles for the two spellings we ask for; the API promises no order
        String body = pages(page(0, 1, "Red dwarf", LONG_TEXT), page(0, 2, "Red Dwarf", LONG_TEXT));
        assertEquals(2, WikipediaClient.exactTitle(json(body), "Red Dwarf").orElseThrow().pageId());
        assertEquals(1, WikipediaClient.exactTitle(json(body), "Red dwarf").orElseThrow().pageId());
    }

    @Test
    void searchOnlyAcceptsAResultTitledLikeTheTopic() throws IOException {
        // what Wikipedia really returned for this topic: close, but not the topic
        String body = pages(page(1, 1, "Extreme weather", LONG_TEXT), page(2, 2, "Climate of Florida", LONG_TEXT));
        assertTrue(WikipediaClient.bestSearchMatch(json(body), "Weather and Climate").isEmpty());
    }

    @Test
    void searchPicksTheBestRankedMatchNotTheFirstListed() throws IOException {
        String body = pages(
                page(3, 3, "Python (genus)", LONG_TEXT),
                page(1, 1, "Python (programming language)", LONG_TEXT),
                page(2, 2, "Monty Python", LONG_TEXT));
        assertEquals(1, WikipediaClient.bestSearchMatch(json(body), "Python").orElseThrow().pageId());
    }

    @Test
    void matchKeyIgnoresCaseQualifiersAndPlurals() {
        assertEquals("python", WikipediaClient.matchKey("Python (programming language)"));
        assertEquals(WikipediaClient.matchKey("Oceans"), WikipediaClient.matchKey("Ocean"));
        assertEquals(WikipediaClient.matchKey("Databases"), WikipediaClient.matchKey("database"));
        assertEquals(WikipediaClient.matchKey("Pre-Algebra"), WikipediaClient.matchKey("Pre-algebra"));
        assertEquals("c++", WikipediaClient.matchKey("C++"));
        // short words keep their s
        assertEquals("gis", WikipediaClient.matchKey("GIS"));
    }

    @Test
    void aPageWithTooLittleTextIsntUsed() throws IOException {
        assertTrue(WikipediaClient.exactTitle(json(pages(page(0, 5, "Stub", "Too short."))), "Stub").isEmpty());
    }

    @Test
    void subTopicsAreSearchedWithTheirSubject() throws Exception {
        FakeTransport transport = new FakeTransport().reply(pages(page(1, 7, "Python (programming language)", LONG_TEXT)));
        Optional<WikipediaClient.Article> found = new WikipediaClient(transport).find("Python", "Programming");
        assertEquals(7, found.orElseThrow().pageId());
        assertEquals(1, transport.asked.size());
        assertEquals("Python Programming", param(transport.asked.get(0), "gsrsearch"));
    }

    @Test
    void subTopicFallsBackToTheExactTitle() throws Exception {
        FakeTransport transport = new FakeTransport()
                .reply(pages(page(1, 1, "Algebra", LONG_TEXT)))
                .reply(pages(page(0, 8, "Algebra 2", LONG_TEXT)));
        assertEquals(8, new WikipediaClient(transport).find("Algebra 2", "Math").orElseThrow().pageId());
        assertEquals("Algebra 2", param(transport.asked.get(1), "titles"));
    }

    @Test
    void subjectsTryTheExactTitleFirstThenSearch() throws Exception {
        FakeTransport transport = new FakeTransport()
                .reply(pages("{\"ns\": 0, \"title\": \"Cooking\", \"missing\": true}"))
                .reply(pages(page(1, 11, "Cooking", LONG_TEXT)));
        assertEquals(11, new WikipediaClient(transport).find("Cooking", null).orElseThrow().pageId());
        assertEquals("Cooking", param(transport.asked.get(1), "gsrsearch"));
    }

    @Test
    void aSetTitleIsLookedUpExactlyWithNoSearch() throws Exception {
        FakeTransport transport = new FakeTransport().reply(pages("{\"ns\": 0, \"title\": \"Outer space\", \"missing\": true}"));
        assertTrue(new WikipediaClient(transport).findTitle("Outer space").isEmpty());
        assertEquals(1, transport.asked.size());
        assertEquals("Outer space", param(transport.asked.get(0), "titles"));
        assertTrue(new WikipediaClient(transport).findTitle(null).isEmpty());
    }

    @Test
    void nothingFoundIsEmptyNotAnError() throws Exception {
        FakeTransport transport = new FakeTransport().reply(pages()).reply("{\"batchcomplete\": true}");
        assertTrue(new WikipediaClient(transport).find("Weather and Climate", null).isEmpty());
    }

    @Test
    void blankTopicNameAsksNothing() throws Exception {
        FakeTransport transport = new FakeTransport();
        assertTrue(new WikipediaClient(transport).find(" ", null).isEmpty());
        assertTrue(transport.asked.isEmpty());
    }

    @Test
    void tooManyRequestsWaitsAsLongAsAsked() {
        FakeTransport transport = new FakeTransport();
        transport.replies.add(new WikipediaClient.Reply(429, "120", ""));
        WikipediaClient.RateLimitedException e = assertThrows(WikipediaClient.RateLimitedException.class,
                () -> new WikipediaClient(transport).find("Calculus", null));
        assertEquals(Duration.ofSeconds(120), e.retryAfter());
    }

    @Test
    void maxlagCountsAsSlowDown() {
        FakeTransport transport = new FakeTransport();
        transport.replies.add(new WikipediaClient.Reply(200, "5", "{\"error\": {\"code\": \"maxlag\"}}"));
        assertThrows(WikipediaClient.RateLimitedException.class, () -> new WikipediaClient(transport).find("Calculus", null));
    }

    @Test
    void retryAfterIsKeptBetweenAMinuteAndAnHour() {
        assertEquals(Duration.ofMinutes(1), WikipediaClient.retryAfter("1"));
        assertEquals(Duration.ofHours(1), WikipediaClient.retryAfter("999999"));
        assertEquals(Duration.ofMinutes(10), WikipediaClient.retryAfter(null));
        assertEquals(Duration.ofMinutes(10), WikipediaClient.retryAfter("Wed, 21 Oct 2026 07:28:00 GMT"));
    }

    @Test
    void errorsDontQuoteTheReplyIntoLogs() {
        FakeTransport transport = new FakeTransport();
        transport.replies.add(new WikipediaClient.Reply(200, null, "<html>secret proxy page</html>"));
        IOException e = assertThrows(IOException.class, () -> new WikipediaClient(transport).find("Calculus", null));
        assertFalse(e.getMessage().contains("secret"));

        FakeTransport failing = new FakeTransport();
        failing.replies.add(new WikipediaClient.Reply(500, null, "oops"));
        assertEquals("Wikipedia returned HTTP 500",
                assertThrows(IOException.class, () -> new WikipediaClient(failing).find("Calculus", null)).getMessage());
    }

    @Test
    void anApiErrorIsAnIOException() {
        FakeTransport transport = new FakeTransport();
        transport.replies.add(new WikipediaClient.Reply(200, null, "{\"error\": {\"code\": \"badvalue\"}}"));
        IOException e = assertThrows(IOException.class, () -> new WikipediaClient(transport).find("Calculus", null));
        assertFalse(e instanceof WikipediaClient.RateLimitedException);
        assertTrue(e.getMessage().contains("badvalue"));
    }

    @Test
    void userAgentNamesTheAppAndOnlyASafeContact() {
        assertEquals("BrainFeedBot/1.0 (educational learning app) java.net.http", WikipediaClient.userAgent(null));
        assertEquals("BrainFeedBot/1.0 (educational learning app; test@sru.edu) java.net.http", WikipediaClient.userAgent(" test@sru.edu "));
        // a new line would let the setting add headers of its own
        assertEquals("BrainFeedBot/1.0 (educational learning app) java.net.http", WikipediaClient.userAgent("test@sru.edu\r\nX-Evil: 1"));
    }

    @Test
    void ratelimitedErrorCountsAsSlowDown() {
        FakeTransport transport = new FakeTransport();
        transport.replies.add(new WikipediaClient.Reply(200, null, "{\"error\": {\"code\": \"ratelimited\"}}"));
        assertThrows(WikipediaClient.RateLimitedException.class, () -> new WikipediaClient(transport).find("Calculus", null));
    }

    @Test
    void readsZippedReplies() throws IOException {
        ByteArrayOutputStream zipped = new ByteArrayOutputStream();
        try (GZIPOutputStream out = new GZIPOutputStream(zipped)) {
            out.write("{\"ok\": true}".getBytes(StandardCharsets.UTF_8));
        }
        assertEquals("{\"ok\": true}", WikipediaClient.readBody(new ByteArrayInputStream(zipped.toByteArray()), true));
        assertEquals("plain", WikipediaClient.readBody(new ByteArrayInputStream("plain".getBytes(StandardCharsets.UTF_8)), false));
    }

    @Test
    void aZipBombIsRefused() throws IOException {
        ByteArrayOutputStream zipped = new ByteArrayOutputStream();
        try (GZIPOutputStream out = new GZIPOutputStream(zipped)) {
            out.write(new byte[WikipediaClient.MAX_REPLY_BYTES * 5]);
        }
        // a few KB zipped, 5 MB unzipped
        assertTrue(zipped.size() < 20_000);
        assertThrows(IOException.class, () -> WikipediaClient.readBody(new ByteArrayInputStream(zipped.toByteArray()), true));
    }

    @Test
    void aReplyThatIsNotRealGzipStillHasItsStreamClosed() {
        boolean[] closed = {false};
        ByteArrayInputStream raw = new ByteArrayInputStream("not zipped at all".getBytes(StandardCharsets.UTF_8)) {
            @Override
            public void close() throws IOException {
                closed[0] = true;
                super.close();
            }
        };
        assertThrows(IOException.class, () -> WikipediaClient.readBody(raw, true));
        assertTrue(closed[0], "the reply stream was left open");
    }

    @Test
    void requestsAreSpacedOut() throws Exception {
        long[] now = {0};
        List<Long> sleeps = new ArrayList<>();
        WikipediaClient.Transport paced = WikipediaClient.paced(uri -> new WikipediaClient.Reply(200, null, "{}"),
                Duration.ofSeconds(3), millis -> {
                    sleeps.add(millis);
                    now[0] += millis * 1_000_000;
                }, () -> now[0]);
        URI uri = URI.create("https://en.wikipedia.org/w/api.php");
        paced.get(uri);
        now[0] += 1_000_000_000L;
        paced.get(uri);
        now[0] += 5_000_000_000L;
        paced.get(uri);
        // the first goes right away, the second waits out the rest of the 3 seconds, the third doesn't wait
        assertEquals(List.of(2000L), sleeps);
    }
}
