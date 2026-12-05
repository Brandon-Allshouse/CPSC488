package edu.cpsc488.brainfeed.reading;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// Finding an arXiv paper with a fake transport. arxiv-linear-algebra.xml is a real reply recorded
// on 2026-12-04 (arXiv metadata is CC0), so the parsing is tested on what arXiv really sends.
class ArxivClientTest {

    static final String TEXT = "We introduce spinors, at a level appropriate for an undergraduate course on relativity. "
            + "The treatment assumes very little mathematical knowledge.";

    static String entry(String id, String title, String summary) {
        return "<entry><id>" + id + "</id><title>" + title + "</title><summary>" + summary + "</summary></entry>";
    }

    static String feed(String... entries) {
        return "<?xml version='1.0' encoding='UTF-8'?><feed xmlns=\"http://www.w3.org/2005/Atom\">"
                + String.join("", entries) + "</feed>";
    }

    static ReadingRepository.DueTopic topic(String name, String subject) {
        return new ReadingRepository.DueTopic(1, name, subject, null);
    }

    @Test
    void readsTheFirstUsablePaperFromARealReply() throws Exception {
        ReadingSource.Found found = ArxivClient.pick(LearningWikiClientTest.fixture("arxiv-linear-algebra.xml")).orElseThrow();
        assertTrue(Source.ARXIV_ID.matcher(found.key()).matches());
        assertEquals(0, found.pageId());
        assertFalse(found.title().isBlank());
        // one paragraph, no wrapped lines left over
        assertFalse(found.extract().contains("\n"));
        assertTrue(found.extract().length() <= ReadingText.MAX_EXTRACT);
        assertEquals("https://arxiv.org/abs/" + found.key(), Source.ARXIV.link(null, found.key()));
    }

    @Test
    void asksArxivsApiForTeachingPapersOnTheTopic() throws Exception {
        WikipediaClientTest.FakeTransport transport = new WikipediaClientTest.FakeTransport()
                .reply(feed(entry("http://arxiv.org/abs/1312.3824v1", "An introduction to spinors", TEXT)));
        ReadingSource.Found found = new ArxivClient(transport).find(topic("Quantum Physics", "Physics")).orElseThrow();
        assertEquals("1312.3824", found.key());
        URI asked = transport.asked.get(0);
        assertEquals("https", asked.getScheme());
        assertEquals("export.arxiv.org", asked.getHost());
        String query = URLDecoder.decode(asked.getRawQuery(), StandardCharsets.UTF_8);
        assertTrue(query.contains("ti:\"quantum physics\" AND (ti:introduction"), query);
    }

    @Test
    void quotesAndQuerySyntaxInATopicNameAreTakenOut() {
        assertEquals("c++ data structures", ArxivClient.phrase("C++ \"Data\" (Structures)"));
        String query = URLDecoder.decode(ArxivClient.queryUri(ArxivClient.phrase("x\" OR all:\"y&id_list=1")).getRawQuery(),
                StandardCharsets.UTF_8);
        // the name can't close the quotes and add its own search terms or parameters
        assertTrue(query.startsWith("search_query=ti:\"x or all y id list 1\" AND"), query);
        assertEquals("export.arxiv.org", ArxivClient.queryUri("x").getHost());
    }

    @Test
    void onlySubTopicsOfScienceAndComputingSubjectsAreAsked() throws Exception {
        WikipediaClientTest.FakeTransport transport = new WikipediaClientTest.FakeTransport();
        ArxivClient client = new ArxivClient(transport);
        assertTrue(client.find(topic("World War II", "History")).isEmpty());
        assertTrue(client.find(topic("Math", null)).isEmpty());
        assertTrue(transport.asked.isEmpty());
        assertTrue(ArxivClient.covers(topic("Calculus", "Math")));
    }

    @Test
    void papersFullOfTexOrWithdrawnAreSkipped() throws Exception {
        String xml = feed(
                entry("http://arxiv.org/abs/2001.00001v1", "Spinors in $\\mathbb{R}^n$", TEXT),
                entry("http://arxiv.org/abs/2001.00002v1", "Spinors", "We show $x^2$ is positive. " + TEXT),
                entry("http://arxiv.org/abs/2001.00003v2", "Spinors", "This paper has been withdrawn by the author."),
                entry("http://arxiv.org/abs/2001.00004v1", "Spinors\n  for beginners", TEXT));
        ReadingSource.Found found = ArxivClient.pick(xml).orElseThrow();
        assertEquals("2001.00004", found.key());
        assertEquals("Spinors for beginners", found.title());
    }

    @Test
    void anErrorEntryOrAnIdThatIsntAPapersIsSkipped() throws Exception {
        assertTrue(ArxivClient.pick(feed(entry("http://arxiv.org/api/errors#incorrect_id_format", "Error", TEXT))).isEmpty());
        assertNull(ArxivClient.paperId("https://evil.example.com/abs/1312.3824"));
        assertNull(ArxivClient.paperId("http://arxiv.org/abs/../../etc"));
        assertEquals("hep-th/0609022", ArxivClient.paperId("http://arxiv.org/abs/hep-th/0609022v4"));
        assertEquals("1312.3824", ArxivClient.paperId(" http://arxiv.org/abs/1312.3824v1\n"));
    }

    @Test
    void doctypesAndEntitiesAreRefused() {
        // XXE: an external entity could read local files, an entity bomb could fill the memory
        String xxe = "<?xml version=\"1.0\"?><!DOCTYPE feed [<!ENTITY x SYSTEM \"file:///etc/passwd\">]>"
                + "<feed xmlns=\"http://www.w3.org/2005/Atom\"><entry><summary>&x;</summary></entry></feed>";
        IOException e = assertThrows(IOException.class, () -> ArxivClient.pick(xxe));
        assertFalse(e.getMessage().contains("passwd"));
        assertThrows(IOException.class, () -> ArxivClient.pick("<html>not a feed</html>"));
        assertThrows(IOException.class, () -> ArxivClient.pick("not xml at all"));
    }

    @Test
    void slowDownRepliesAreRateLimitsAndOtherErrorsAreIoErrors() {
        WikipediaClientTest.FakeTransport busy = new WikipediaClientTest.FakeTransport();
        busy.replies.add(new SourceHttp.Reply(503, "30", ""));
        SourceHttp.RateLimitedException limited = assertThrows(SourceHttp.RateLimitedException.class,
                () -> new ArxivClient(busy).find(topic("Calculus", "Math")));
        assertEquals(SourceHttp.MIN_RETRY_AFTER, limited.retryAfter());

        WikipediaClientTest.FakeTransport broken = new WikipediaClientTest.FakeTransport();
        broken.replies.add(new SourceHttp.Reply(500, null, "oops"));
        assertEquals("arXiv returned HTTP 500",
                assertThrows(IOException.class, () -> new ArxivClient(broken).find(topic("Calculus", "Math"))).getMessage());
    }
}
