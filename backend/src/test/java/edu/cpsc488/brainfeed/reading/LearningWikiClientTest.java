package edu.cpsc488.brainfeed.reading;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// Picking a Wikibooks or Wikiversity page with a fake transport. The fixtures in
// src/test/resources/reading are real API replies recorded on 2026-12-04 (text CC BY-SA 4.0,
// from en.wikibooks.org and en.wikiversity.org), so the tests see what the sites really send.
class LearningWikiClientTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    static String fixture(String name) throws IOException {
        try (InputStream in = LearningWikiClientTest.class.getResourceAsStream("/reading/" + name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    static JsonNode json(String name) throws IOException {
        return MAPPER.readTree(fixture(name));
    }

    static ReadingRepository.DueTopic topic(String name, String subject) {
        return new ReadingRepository.DueTopic(1, name, subject, null);
    }

    // a subject as the refresher passes it: with the title set by hand and the one Wikipedia found
    static ReadingRepository.DueTopic subject(String name, String wikipediaTitle, String foundTitle) {
        return new ReadingRepository.DueTopic(1, name, null, wikipediaTitle, foundTitle, null);
    }

    static Optional<ReadingSource.Found> pick(String fixture, ReadingRepository.DueTopic topic) throws IOException {
        return LearningWikiClient.pick(json(fixture), topic);
    }

    // Real replies where the first picker chose a page that wasn't about the topic (seen live on
    // 2026-12-05). Each must now be a miss, never the wrong page.
    @Test
    void pagesWhereTheTopicIsOnlyASideWordAreRefused() throws Exception {
        ReadingRepository.DueTopic math = subject("Math", null, "Mathematics");
        ReadingRepository.DueTopic space = subject("Space", "Outer space", "Outer space");
        ReadingRepository.DueTopic programming = subject("Programming", "Computer programming", "Computer programming");
        // "C programming/Further math", "Lua/Math Library"
        assertTrue(pick("wikibooks-math.json", math).isEmpty());
        assertTrue(pick("wikiversity-math.json", math).isEmpty());
        // "Math for Non-Geeks/Vector space", "Natural Inclusion/space"
        assertTrue(pick("wikibooks-space.json", space).isEmpty());
        assertTrue(pick("wikiversity-space.json", space).isEmpty());
        assertTrue(pick("wikibooks-outer-space.json", space).isEmpty());
        assertTrue(pick("wikiversity-outer-space.json", space).isEmpty());
        // "Ada Programming" and the other one-language books
        assertTrue(pick("wikibooks-programming.json", programming).isEmpty());
        // "Mathematics for Chemistry", "Organic Chemistry", "Computational Chemistry"
        assertTrue(pick("wikibooks-chemistry.json", subject("Chemistry", null, "Chemistry")).isEmpty());
        // "Physics Exercises", "FHSST Physics", "A-level Physics", "VCE Physics"
        assertTrue(pick("wikibooks-physics.json", subject("Physics", null, "Physics")).isEmpty());
        // "Unsolved Problems in Biology/What is Life?", "Cell Biology", "AP Biology"
        assertTrue(pick("wikibooks-biology.json", subject("Biology", null, "Biology")).isEmpty());
    }

    @Test
    void aGeneralBookOnTheTopicIsPicked() throws Exception {
        // not "Canadian History" or "European History", which come first
        assertEquals("World History", pick("wikibooks-history.json", subject("History", null, "History")).orElseThrow().title());
        // the full name Wikipedia found is what the books are called
        ReadingRepository.DueTopic programming = subject("Programming", "Computer programming", "Computer programming");
        assertEquals("Computer Programming", pick("wikibooks-computer-programming.json", programming).orElseThrow().title());
        assertEquals("Computer Programming", pick("wikiversity-computer-programming.json", programming).orElseThrow().title());
    }

    @Test
    void theOpeningChapterOfAGeneralBookCounts() throws Exception {
        String title = pick("wikibooks-economics.json", subject("Economics", null, "Economics")).orElseThrow().title();
        assertTrue(List.of("Principles of Economics", "Principles of Economics: What Is Economics", "General Economics",
                "General Economics: Introduction to Economics").contains(title), title);
    }

    @Test
    void aSubjectIsSearchedByItsFullNameAndASubTopicWithItsSubject() {
        assertEquals("Mathematics", LearningWikiClient.searchQuery(subject("Math", null, "Mathematics")));
        assertEquals("Outer space", LearningWikiClient.searchQuery(subject("Space", "Outer space", "Space")));
        assertEquals("History", LearningWikiClient.searchQuery(subject("History", null, null)));
        assertEquals("Grammar English", LearningWikiClient.searchQuery(topic("Grammar", "English")));
    }

    @Test
    void aSubTopicsBookMayCarryItsSubjectsName() {
        List<java.util.Set<String>> python = LearningWikiClient.names("Python");
        java.util.Set<String> programming = new java.util.LinkedHashSet<>(LearningWikiClient.words("Programming"));
        assertTrue(LearningWikiClient.aboutAsAWhole("Python Programming", python, programming));
        assertFalse(LearningWikiClient.aboutAsAWhole("Python Programming", python, java.util.Set.of()));
        assertFalse(LearningWikiClient.aboutAsAWhole("Ada Programming", LearningWikiClient.names("Programming"), java.util.Set.of()));
    }

    @Test
    void asksOnlyTheWikisOwnApiWithTheTopicAndSubject() throws Exception {
        WikipediaClientTest.FakeTransport transport = new WikipediaClientTest.FakeTransport()
                .reply(fixture("wikibooks-calculus-math.json"));
        new LearningWikiClient(Source.WIKIBOOKS, transport).find(topic("Calculus", "Math"));
        assertEquals("en.wikibooks.org", transport.asked.get(0).getHost());
        assertEquals("https", transport.asked.get(0).getScheme());
        assertEquals("Calculus Math", WikipediaClientTest.param(transport.asked.get(0), "gsrsearch"));
        assertEquals("0", WikipediaClientTest.param(transport.asked.get(0), "gsrnamespace"));

        WikipediaClientTest.FakeTransport other = new WikipediaClientTest.FakeTransport().reply("{\"query\": {\"pages\": []}}");
        new LearningWikiClient(Source.WIKIVERSITY, other).find(topic("x&action=delete#@evil.example.com/", null));
        assertEquals("en.wikiversity.org", other.asked.get(0).getHost());
        assertEquals("x&action=delete#@evil.example.com/", WikipediaClientTest.param(other.asked.get(0), "gsrsearch"));
    }

    @Test
    void aChapterDeepInsideABookIsntAGeneralRead() throws Exception {
        // the old picker took "Calculus/Integration techniques/Recognizing Derivatives...", a
        // narrow chapter; the top results are notes for editors. A miss is better.
        assertTrue(LearningWikiClient.pick(json("wikibooks-calculus-math.json"), "Calculus", "Math").isEmpty());
    }

    @Test
    void aTitleAboutSomethingElseAsWellIsntUsed() throws Exception {
        // "History of Photography as Fine Art" is ranked first, but it's about art history
        ReadingSource.Found found = LearningWikiClient.pick(json("wikiversity-photography-art.json"), "Photography", "Art").orElseThrow();
        assertEquals(31989, found.pageId());
    }

    @Test
    void aBookTitledLikeTheTopicComesBeforeOtherMatches() throws Exception {
        ReadingSource.Found found = LearningWikiClient.pick(json("wikiversity-photography-art.json"), "Photography", null).orElseThrow();
        assertEquals(31989, found.pageId());
        assertEquals("Photography", found.title());
    }

    @Test
    void aPageThatOnlyTalksAboutTheWikiIsntUsed() throws Exception {
        // Wikiversity's "Ethics" page is one sentence about the resource itself
        ReadingSource.Found found = LearningWikiClient.pick(json("wikiversity-ethics-philosophy.json"), "Ethics", "Philosophy").orElseThrow();
        assertEquals(3120, found.pageId());
        assertTrue(found.extract().startsWith("The field of ethics deals with"));
    }

    @Test
    void theTextIsCleanPlainProse() throws Exception {
        for (String name : List.of("wikibooks-calculus-math.json", "wikibooks-grammar-english.json",
                "wikibooks-accounting-business.json", "wikiversity-photography-art.json", "wikiversity-ethics-philosophy.json")) {
            Optional<ReadingSource.Found> found = LearningWikiClient.pick(json(name), name.contains("calculus") ? "Calculus"
                    : name.contains("grammar") ? "Grammar" : name.contains("accounting") ? "Accounting"
                    : name.contains("photography") ? "Photography" : "Ethics", null);
            if (found.isEmpty()) {
                continue;
            }
            String text = found.get().extract();
            assertTrue(text.length() >= LearningWikiClient.MIN_PROSE && text.length() <= ReadingText.MAX_EXTRACT, name);
            assertFalse(text.toLowerCase().contains("wikibook"), name);
            assertFalse(text.toLowerCase().contains("contribut"), name);
            assertFalse(text.contains("Table Of Contents"), name);
        }
    }

    @Test
    void nothingThatFitsIsEmptyNotAGuess() throws Exception {
        assertTrue(LearningWikiClient.pick(json("wikiversity-photography-art.json"), "Thermodynamics", null).isEmpty());
        assertTrue(LearningWikiClient.pick(MAPPER.readTree("{\"batchcomplete\": true}"), "Calculus", null).isEmpty());
    }

    @Test
    void wordsIgnoreFillerAndPlurals() {
        assertEquals(List.of("wave", "sound"), LearningWikiClient.words("Waves and Sound"));
        assertTrue(LearningWikiClient.containsAll("Sound waves for beginners", List.of("wave", "sound")));
        // a word inside another word doesn't count
        assertFalse(LearningWikiClient.containsAll("How to start", List.of("art")));
    }

    @Test
    void slowDownRepliesAreRateLimits() {
        WikipediaClientTest.FakeTransport transport = new WikipediaClientTest.FakeTransport();
        transport.replies.add(new SourceHttp.Reply(429, "120", ""));
        assertThrows(SourceHttp.RateLimitedException.class,
                () -> new LearningWikiClient(Source.WIKIBOOKS, transport).find(topic("Calculus", null)));
    }

    @Test
    void aPickedPageWithALeadPictureGetsItFromTheSameWiki() throws Exception {
        // the Ethics fixture with a lead picture added to every page
        ObjectNode body = (ObjectNode) json("wikiversity-ethics-philosophy.json");
        body.path("query").path("pages").forEach(page -> ((ObjectNode) page).put("pageimage", "Photosynthesis_en.svg"));
        WikipediaClientTest.FakeTransport transport = new WikipediaClientTest.FakeTransport()
                .reply(body.toString())
                .reply(fixture("commons-imageinfo-photosynthesis.json"));
        ReadingSource.Found found = new LearningWikiClient(Source.WIKIVERSITY, transport).find(topic("Ethics", "Philosophy"))
                .orElseThrow();
        assertEquals("Photosynthesis en.svg", found.image().file());
        assertEquals(2, transport.asked.size());
        assertEquals("en.wikiversity.org", transport.asked.get(1).getHost());
    }

    @Test
    void onlyTheTwoLearningWikis() {
        assertThrows(IllegalArgumentException.class, () -> new LearningWikiClient(Source.ARXIV, uri -> null));
    }

    @Test
    void aBlankTopicAsksNothing() throws Exception {
        WikipediaClientTest.FakeTransport transport = new WikipediaClientTest.FakeTransport();
        assertTrue(new LearningWikiClient(Source.WIKIBOOKS, transport).find(topic(" ", null)).isEmpty());
        assertTrue(transport.asked.isEmpty());
    }
}
