package edu.cpsc488.brainfeed.reading;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// Picking an open-access work on OpenAlex with a fake transport and a recorded reply (three works
// found by title.search:photosynthesis with search=biology), plus hostile abstracts and replies.
class OpenAlexClientTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final ReadingRepository.DueTopic PHOTOSYNTHESIS =
            new ReadingRepository.DueTopic(7, "Photosynthesis", "Biology", null);
    private static final Clock NOON = Clock.fixed(Instant.parse("2026-12-06T12:00:00Z"), ZoneOffset.UTC);

    static String fixture() throws IOException {
        return LearningWikiClientTest.fixture("openalex-photosynthesis.json");
    }

    static ObjectNode reply() throws IOException {
        return (ObjectNode) MAPPER.readTree(fixture());
    }

    static ObjectNode work(ObjectNode reply, int i) {
        return (ObjectNode) reply.path("results").path(i);
    }

    static OpenAlexClient client(WikipediaClientTest.FakeTransport transport) {
        return new OpenAlexClient(transport, 5, NOON);
    }

    @Test
    void picksTheMostRelevantWellCitedWorkAndCreditsItsAuthors() throws IOException {
        ReadingSource.Found found = OpenAlexClient.pick(reply(), "Photosynthesis").orElseThrow();
        assertEquals("W3005917828", found.key());
        assertEquals(0, found.pageId());
        assertEquals("A wish list for synthetic biology in photosynthesis research", found.title());
        assertTrue(found.extract().startsWith("This perspective summarizes the presentations"));
        assertTrue(found.extract().length() <= ReadingText.MAX_EXTRACT);
        assertEquals("Xin-Guang Zhu, Donald R. Ort, Martin A. J. Parry and others", found.authors());
        assertEquals(2020, found.year());
        assertEquals("cc-by", found.license());
        assertNull(found.image());
        assertEquals("https://openalex.org/works/W3005917828", Source.OPENALEX.link(null, found.key()));
    }

    @Test
    void theTitleMustHoldTheTopicsWords() throws IOException {
        assertTrue(OpenAlexClient.pick(reply(), "Mitochondria").isEmpty());
        assertTrue(OpenAlexClient.pick(reply(), "").isEmpty());
        assertTrue(OpenAlexClient.pick(reply(), null).isEmpty());
    }

    @Test
    void retractedFrontMatterUnlicensedAndUncitedWorksAreSkipped() throws IOException {
        for (String change : new String[]{"retracted", "paratext", "license", "nc-license", "citations", "id", "no-authors", "tex"}) {
            ObjectNode reply = reply();
            ObjectNode best = work(reply, 0);
            switch (change) {
                case "retracted" -> best.put("is_retracted", true);
                case "paratext" -> best.put("is_paratext", true);
                case "license" -> best.remove("best_oa_location");
                case "nc-license" -> ((ObjectNode) best.path("best_oa_location")).put("license", "cc-by-nc");
                case "citations" -> best.put("cited_by_count", 3);
                case "id" -> best.put("id", "https://evil.example.com/W3005917828");
                case "no-authors" -> best.putArray("authorships");
                default -> best.put("display_name", "Photosynthesis with $\\mathbb{R}^n$");
            }
            ReadingSource.Found found = OpenAlexClient.pick(reply, "Photosynthesis").orElseThrow();
            assertFalse(found.key().equals("W3005917828"), change);
        }
    }

    @Test
    void markupInTitlesAndALeadingAbstractLabelAreRemoved() throws IOException {
        ObjectNode reply = reply();
        work(reply, 0).put("display_name", "A <i>wish list</i> for photosynthesis");
        String text = "Abstract This review explains how plants capture light and turn it into sugar for the rest of the cell to use.";
        String[] words = text.split(" ");
        // a repeated word gets all its positions in one list, the way OpenAlex sends it
        ObjectNode clean = MAPPER.createObjectNode();
        for (int i = 0; i < words.length; i++) {
            ArrayNode places = clean.has(words[i]) ? (ArrayNode) clean.get(words[i]) : clean.putArray(words[i]);
            places.add(i);
        }
        work(reply, 0).set("abstract_inverted_index", clean);
        ReadingSource.Found found = OpenAlexClient.pick(reply, "Photosynthesis").orElseThrow();
        assertEquals("A wish list for photosynthesis", found.title());
        assertTrue(found.extract().startsWith("This review explains"), found.extract());
    }

    @Test
    void theAbstractIsRebuiltInOrder() throws IOException {
        JsonNode index = MAPPER.readTree("""
                {"the": [0, 4], "cell": [1], "makes": [2], "energy.": [5], "all": [3]}""");
        assertEquals("the cell makes all the energy.", OpenAlexClient.rebuildAbstract(index).orElseThrow());
    }

    @Test
    void aGapEndsTheAbstractAtItsLastWholeSentence() throws IOException {
        // real indexes skip some positions far into long abstracts
        JsonNode index = MAPPER.readTree("""
                {"Plants": [0], "grow.": [1], "They": [2], "need": [3], "light": [4], "lost": [9]}""");
        assertEquals("Plants grow.", OpenAlexClient.rebuildAbstract(index).orElseThrow());
        JsonNode noSentence = MAPPER.readTree("""
                {"Plants": [0], "grow": [1], "lost": [5]}""");
        assertTrue(OpenAlexClient.rebuildAbstract(noSentence).isEmpty());
    }

    @Test
    void malformedOrHugeIndexesAreRefused() throws IOException {
        for (String bad : new String[]{
                "null", "[]", "{}", "\"text\"", "42",
                "{\"a\": [0], \"b\": [0]}",              // one position twice
                "{\"a\": [-1]}",                          // negative
                "{\"a\": [0.5]}",                         // not a whole number
                "{\"a\": [\"0\"]}",                       // a string
                "{\"a\": [99999999999]}",                 // too big for an int
                "{\"a\": 0}",                             // not a list
                "{\"a\": []}",                            // empty list
                "{\"" + "x".repeat(101) + "\": [0]}",     // a word far too long
        }) {
            assertTrue(OpenAlexClient.rebuildAbstract(MAPPER.readTree(bad)).isEmpty(), bad);
        }
        assertTrue(OpenAlexClient.rebuildAbstract(null).isEmpty());

        ObjectNode tooManyWords = MAPPER.createObjectNode();
        for (int i = 0; i <= OpenAlexClient.MAX_INDEX_ENTRIES; i++) {
            tooManyWords.putArray("w" + i).add(i);
        }
        assertTrue(OpenAlexClient.rebuildAbstract(tooManyWords).isEmpty());

        ObjectNode tooManyPositions = MAPPER.createObjectNode();
        ArrayNode places = tooManyPositions.putArray("the");
        for (int i = 0; i <= OpenAlexClient.MAX_POSITIONS; i++) {
            places.add(i);
        }
        assertTrue(OpenAlexClient.rebuildAbstract(tooManyPositions).isEmpty());
    }

    @Test
    void aLongAbstractIsCutToWholeSentences() throws IOException {
        ObjectNode index = MAPPER.createObjectNode();
        // 500 words in 100 five-word sentences: only the first MAX_WORDS positions are used
        for (int i = 0; i < 500; i++) {
            String word = (i % 5 == 4) ? "end" + i + "." : "w" + i;
            index.putArray(word).add(i);
        }
        String text = OpenAlexClient.rebuildAbstract(index).orElseThrow();
        assertTrue(text.endsWith("."));
        assertTrue(text.split(" ").length <= OpenAlexClient.MAX_WORDS);
    }

    @Test
    void authorsAreCleanedAndShortened() throws IOException {
        assertEquals("Ada Lovelace", OpenAlexClient.authors(MAPPER.readTree("""
                [{"author": {"display_name": "Ada\\u200b Lovelace"}}]""")));
        assertEquals("A, B, C and others", OpenAlexClient.authors(MAPPER.readTree("""
                [{"author": {"display_name": "A"}}, {"author": {"display_name": "B"}}, {"author": {"display_name": ""}},
                 {"author": {"display_name": "C"}}, {"author": {"display_name": "D"}}]""")));
        assertNull(OpenAlexClient.authors(MAPPER.readTree("[]")));
        assertNull(OpenAlexClient.authors(MAPPER.readTree("[{\"author\": {}}]")));
        assertNull(OpenAlexClient.authors(MAPPER.readTree("{}")));
    }

    @Test
    void oddYearsAreLeftOut() throws IOException {
        assertEquals(2020, OpenAlexClient.year(MAPPER.readTree("2020")));
        assertNull(OpenAlexClient.year(MAPPER.readTree("-5")));
        assertNull(OpenAlexClient.year(MAPPER.readTree("99999")));
        assertNull(OpenAlexClient.year(MAPPER.readTree("\"2020\"")));
        assertNull(OpenAlexClient.year(MAPPER.readTree("null")));
    }

    @Test
    void workIdsMustLookLikeOne() {
        assertEquals("W3005917828", OpenAlexClient.workId("https://openalex.org/W3005917828"));
        assertNull(OpenAlexClient.workId("https://openalex.org/A123"));
        assertNull(OpenAlexClient.workId("http://openalex.org/W1"));
        assertNull(OpenAlexClient.workId("https://openalex.org/W1/../../x"));
        assertNull(OpenAlexClient.workId("W1"));
        assertNull(OpenAlexClient.workId(null));
    }

    @Test
    void theQueryCantAddFiltersOperatorsOrParameters() {
        assertEquals("ai and data science", OpenAlexClient.phrase("AI and Data Science"));
        assertEquals("c sharp x y", OpenAlexClient.phrase("C#, sharp: x|y"));
        assertEquals("not", OpenAlexClient.phrase("NOT"));
        assertEquals("", OpenAlexClient.phrase("!!!"));
        URI uri = OpenAlexClient.searchUri(OpenAlexClient.phrase("Cells&per_page=200,is_oa:false"), "biology");
        assertEquals("https", uri.getScheme());
        assertEquals("api.openalex.org", uri.getHost());
        assertEquals("/works", uri.getPath());
        assertTrue(SourceHttp.allowed(uri));
        String filter = WikipediaClientTest.param(uri, "filter");
        assertTrue(filter.startsWith("title.search:cells per page 200 is oa false,open_access.is_oa:true,"), filter);
        assertTrue(filter.contains("best_oa_location.license:cc-by|cc-by-sa|cc0|public-domain"));
        assertTrue(filter.contains("is_retracted:false"));
        assertTrue(filter.contains("cited_by_count:>9"));
        assertEquals("biology", WikipediaClientTest.param(uri, "search"));
        assertEquals(String.valueOf(OpenAlexClient.RESULTS), WikipediaClientTest.param(uri, "per_page"));
        // no key in the URL, ever (it goes in a header)
        assertNull(WikipediaClientTest.param(uri, "api_key"));
        assertNull(WikipediaClientTest.param(OpenAlexClient.searchUri("cells", ""), "search"));
    }

    @Test
    void findSendsOneRequestForASubTopicAndNoneForASubject() throws Exception {
        WikipediaClientTest.FakeTransport transport = new WikipediaClientTest.FakeTransport().reply(fixture());
        OpenAlexClient client = client(transport);
        assertEquals("W3005917828", client.find(PHOTOSYNTHESIS).orElseThrow().key());
        assertEquals(1, transport.asked.size());
        assertEquals("photosynthesis", WikipediaClientTest.param(transport.asked.getFirst(), "filter")
                .split(",")[0].substring("title.search:".length()));

        assertTrue(client.find(new ReadingRepository.DueTopic(1, "Biology", null, null)).isEmpty());
        assertTrue(client.find(new ReadingRepository.DueTopic(2, "???", "Biology", null)).isEmpty());
        assertEquals(1, transport.asked.size());
        assertEquals(Source.OPENALEX, client.source());
    }

    @Test
    void slowDownErrorsAndStrangeRepliesAreReported() throws Exception {
        WikipediaClientTest.FakeTransport busy = new WikipediaClientTest.FakeTransport();
        busy.replies.add(new SourceHttp.Reply(429, "300", ""));
        SourceHttp.RateLimitedException e = assertThrows(SourceHttp.RateLimitedException.class,
                () -> client(busy).find(PHOTOSYNTHESIS));
        assertEquals(Duration.ofSeconds(300), e.retryAfter());

        WikipediaClientTest.FakeTransport forbidden = new WikipediaClientTest.FakeTransport();
        forbidden.replies.add(new SourceHttp.Reply(403, null, "{\"error\": \"bad key sk-secret\"}"));
        IOException denied = assertThrows(IOException.class, () -> client(forbidden).find(PHOTOSYNTHESIS));
        assertFalse(denied.getMessage().contains("sk-secret"));

        for (String body : new String[]{"<html>nope</html>", "{\"meta\": {}}", "", "{\"results\": 5}"}) {
            WikipediaClientTest.FakeTransport strange = new WikipediaClientTest.FakeTransport().reply(body);
            IOException error = assertThrows(IOException.class, () -> client(strange).find(PHOTOSYNTHESIS));
            assertFalse(error.getMessage().contains("nope"));
        }
        WikipediaClientTest.FakeTransport empty = new WikipediaClientTest.FakeTransport().reply("{\"results\": []}");
        assertEquals(Optional.empty(), client(empty).find(PHOTOSYNTHESIS));
    }

    @Test
    void ourDailyCapPausesUntilMidnightUtc() throws Exception {
        WikipediaClientTest.FakeTransport transport = new WikipediaClientTest.FakeTransport();
        for (int i = 0; i < 5; i++) {
            transport.reply("{\"results\": []}");
        }
        OpenAlexClient client = client(transport);
        for (int i = 0; i < 5; i++) {
            client.find(PHOTOSYNTHESIS);
        }
        assertEquals(0, client.leftToday());
        SourceHttp.RateLimitedException e = assertThrows(SourceHttp.RateLimitedException.class, () -> client.find(PHOTOSYNTHESIS));
        assertEquals(Duration.ofHours(12), e.retryAfter());
        // the sixth was never sent
        assertEquals(5, transport.asked.size());

        // a new day starts a new count
        OpenAlexClient tomorrow = new OpenAlexClient(transport, 5, Clock.offset(NOON, Duration.ofDays(1)));
        assertEquals(5, tomorrow.leftToday());
    }

    @Test
    void theDailyCapsStayWellUnderOpenAlexsBudgets() {
        // keyless: about 100 searches a day shared by the whole IP address; a free key: about 1000
        assertTrue(OpenAlexClient.DAILY_LIMIT_WITHOUT_KEY <= 50);
        assertTrue(OpenAlexClient.DAILY_LIMIT_WITH_KEY <= 500);
        assertEquals(OpenAlexClient.DAILY_LIMIT_WITHOUT_KEY, new OpenAlexClient(null, false).leftToday());
        assertEquals(OpenAlexClient.DAILY_LIMIT_WITH_KEY, new OpenAlexClient(null, true).leftToday());
        assertTrue(OpenAlexClient.MIN_GAP.compareTo(Duration.ofMillis(100)) > 0);
    }

    @Test
    void onlyKeyShapedValuesAreUsedAsTheKey() {
        assertEquals("abcDEF123_-", OpenAlexClient.validKey("  abcDEF123_- "));
        assertNull(OpenAlexClient.validKey(null));
        assertNull(OpenAlexClient.validKey(""));
        assertNull(OpenAlexClient.validKey("short"));
        assertNull(OpenAlexClient.validKey("has space inside"));
        assertNull(OpenAlexClient.validKey("abcdefgh\r\nX-Evil: 1"));
    }
}
