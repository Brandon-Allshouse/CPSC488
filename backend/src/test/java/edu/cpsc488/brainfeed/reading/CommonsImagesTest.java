package edu.cpsc488.brainfeed.reading;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.URI;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// A wiki page's lead picture from Wikimedia Commons: only free files, only Commons' own thumbnail
// addresses, and the credit cleaned from HTML. Uses a recorded imageinfo reply and a fake transport.
class CommonsImagesTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String NAME = "Photosynthesis en.svg";
    private static final String THUMB = "https://upload.wikimedia.org/wikipedia/commons/thumb/5/55/Photosynthesis_en.svg/"
            + "960px-Photosynthesis_en.svg.png";
    private static final String TEXT = "Photosynthesis is the way plants turn light into chemical energy. "
            + "It happens in the chloroplasts of their leaves.";

    static ObjectNode reply() throws IOException {
        return (ObjectNode) MAPPER.readTree(LearningWikiClientTest.fixture("commons-imageinfo-photosynthesis.json"));
    }

    // the one file page of the reply, to change in a test
    static ObjectNode file(ObjectNode reply) {
        return (ObjectNode) reply.path("query").path("pages").path(0);
    }

    static ObjectNode info(ObjectNode reply) {
        return (ObjectNode) file(reply).path("imageinfo").path(0);
    }

    static void setLicense(ObjectNode reply, String license) {
        ((ObjectNode) info(reply).path("extmetadata").path("LicenseShortName")).put("value", license);
    }

    @Test
    void aFreeCommonsFileBecomesAPictureWithItsCredit() throws IOException {
        WikiImage image = CommonsImages.parse(reply(), NAME).orElseThrow();
        assertEquals(THUMB, image.url());
        assertEquals(640, image.width());
        assertEquals(640, image.height());
        assertEquals("CC BY-SA 4.0", image.license());
        // only the first line of the Artist HTML, as text
        assertEquals("At09kg, Wattcle, Nefronus", image.artist());
        assertEquals(NAME, image.file());
        assertEquals("https://commons.wikimedia.org/wiki/File:Photosynthesis_en.svg", image.filePage());
    }

    @Test
    void filesNotOnCommonsOrNotFreeAreLeftOut() throws IOException {
        ObjectNode local = reply();
        file(local).put("imagerepository", "local");
        assertTrue(CommonsImages.parse(local, NAME).isEmpty());

        ObjectNode nonFree = reply();
        ((ObjectNode) info(nonFree).path("extmetadata")).putObject("NonFree").put("value", "true");
        assertTrue(CommonsImages.parse(nonFree, NAME).isEmpty());

        for (String license : new String[]{"GFDL", "Fair use", "CC BY-NC-SA 4.0", "CC BY-ND 4.0", "", "<b>CC BY 4.0</b> or not"}) {
            ObjectNode other = reply();
            setLicense(other, license);
            assertTrue(CommonsImages.parse(other, NAME).isEmpty(), license);
        }
        for (String license : new String[]{"CC BY 2.0", "CC BY-SA 3.0 de", "CC0", "Public domain"}) {
            ObjectNode free = reply();
            setLicense(free, license);
            assertEquals(license, CommonsImages.parse(free, NAME).orElseThrow().license());
        }
    }

    @Test
    void aReplyForAnotherFileOrWithoutSizesIsLeftOut() throws IOException {
        assertTrue(CommonsImages.parse(reply(), "Something else.svg").isEmpty());
        ObjectNode noSize = reply();
        info(noSize).remove("thumbheight");
        assertTrue(CommonsImages.parse(noSize, NAME).isEmpty());
        ObjectNode huge = reply();
        info(huge).put("thumbwidth", 99999);
        assertTrue(CommonsImages.parse(huge, NAME).isEmpty());
        ObjectNode notAnImage = reply();
        info(notAnImage).put("mime", "application/pdf");
        assertTrue(CommonsImages.parse(notAnImage, NAME).isEmpty());
        assertTrue(CommonsImages.parse(MAPPER.readTree("{}"), NAME).isEmpty());
        assertTrue(CommonsImages.parse(MAPPER.readTree("[1, 2]"), NAME).isEmpty());
    }

    @Test
    void onlyCommonsOwnThumbnailAddressForThatFileIsKept() {
        // what Commons hands out now, on either of its hosts, with its tracking query dropped
        assertEquals(THUMB, CommonsImages.canonicalUrl("https://thumb.wikimedia.org/wikipedia/commons/thumb/5/55/"
                + "Photosynthesis_en.svg/960px-Photosynthesis_en.svg.png?utm_source=x", NAME));
        assertEquals(THUMB, CommonsImages.canonicalUrl(THUMB, NAME));
        // the name is written by us, every character but letters, digits and -._~ encoded
        assertEquals("https://upload.wikimedia.org/wikipedia/commons/thumb/6/66/Lampyridae_%2815601446146%29.jpg/"
                        + "960px-Lampyridae_%2815601446146%29.jpg",
                CommonsImages.canonicalUrl("https://thumb.wikimedia.org/wikipedia/commons/thumb/6/66/"
                        + "Lampyridae_%2815601446146%29.jpg/960px-Lampyridae_%2815601446146%29.jpg", "Lampyridae (15601446146).jpg"));
        // a small JPEG is linked as it is
        assertEquals("https://upload.wikimedia.org/wikipedia/commons/1/11/Chloroplast-new.jpg",
                CommonsImages.canonicalUrl("https://upload.wikimedia.org/wikipedia/commons/1/11/Chloroplast-new.jpg?x=1",
                        "Chloroplast-new.jpg"));

        // another host, plain http, a port, user info
        assertNull(CommonsImages.canonicalUrl(THUMB.replace("upload.wikimedia.org", "evil.example.com"), NAME));
        assertNull(CommonsImages.canonicalUrl(THUMB.replace("https:", "http:"), NAME));
        assertNull(CommonsImages.canonicalUrl(THUMB.replace("upload.wikimedia.org", "upload.wikimedia.org:8443"), NAME));
        assertNull(CommonsImages.canonicalUrl(THUMB.replace("https://", "https://me@"), NAME));
        // the folders don't match the name's MD5, so it's some other file
        assertNull(CommonsImages.canonicalUrl(THUMB.replace("/5/55/", "/a/ab/"), NAME));
        // another file's thumbnail in the right folder, a path trick, a strange size, a PDF page
        assertNull(CommonsImages.canonicalUrl(THUMB.replace("960px-Photosynthesis_en.svg.png", "960px-Other.png"), NAME));
        assertNull(CommonsImages.canonicalUrl(THUMB.replace("960px-", "960px-../../"), NAME));
        assertNull(CommonsImages.canonicalUrl(THUMB.replace("960px-", "9px-"), NAME));
        assertNull(CommonsImages.canonicalUrl(THUMB.replace("960px-", "page1-960px-"), NAME));
        // an SVG original isn't linked straight (only thumbnails of it)
        assertNull(CommonsImages.canonicalUrl("https://upload.wikimedia.org/wikipedia/commons/5/55/Photosynthesis_en.svg", NAME));
        assertNull(CommonsImages.canonicalUrl("not a url", NAME));
        assertNull(CommonsImages.canonicalUrl("", NAME));
        assertNull(CommonsImages.canonicalUrl("javascript:alert(1)", NAME));
    }

    @Test
    void theArtistIsPlainTextFromTheFirstLine() {
        assertEquals("Pavel Kirillov from St.Petersburg, Russia", CommonsImages.artist(
                "<a rel=\"nofollow\" class=\"external text\" href=\"https://www.flickr.com/people/74834643@N07\">Pavel Kirillov</a>"
                        + " from St.Petersburg, Russia"));
        // tags go, and what's left is only ever shown as text, so a decoded "<script>" is harmless
        assertEquals("Tom & Jerry <script>alert(1)", CommonsImages.artist("Tom &amp; Jerry &lt;script&gt;<script>alert(1)</script>"));
        // decoded once only
        assertEquals("&lt;b&gt;", CommonsImages.artist("&amp;lt;b&amp;gt;"));
        assertEquals("Ünïcode", CommonsImages.artist("&#220;n&#xEF;code"));
        // zero-width and right-to-left marks are removed
        assertEquals("Ada Lovelace", CommonsImages.artist("Ada​ Lovelace‮"));
        assertNull(CommonsImages.artist(""));
        assertNull(CommonsImages.artist(null));
        assertNull(CommonsImages.artist("<p> </p><br>"));
        String longName = "word ".repeat(100);
        String cut = CommonsImages.artist(longName);
        assertTrue(cut.length() <= WikiImage.MAX_ARTIST);
        assertTrue(cut.endsWith("…"));
        // an unclosed tag doesn't leak markup
        assertEquals("Someone", CommonsImages.artist("Someone<img src=x onerror=alert(1)"));
    }

    @Test
    void pageImageNamesAreChecked() {
        assertEquals(NAME, CommonsImages.fileName("Photosynthesis_en.svg"));
        assertNull(CommonsImages.fileName(""));
        assertNull(CommonsImages.fileName(null));
        assertNull(CommonsImages.fileName("Notes.txt"));
        assertNull(CommonsImages.fileName("a/../b.jpg"));
        assertNull(CommonsImages.fileName("File:Evil.jpg"));
        assertNull(CommonsImages.fileName("x|y.jpg"));
        assertNull(CommonsImages.fileName("x".repeat(300) + ".jpg"));
    }

    @Test
    void theLookupAsksTheSameWikiForOneFile() {
        URI uri = CommonsImages.imageInfoUri(Source.WIKIBOOKS, NAME);
        assertEquals("en.wikibooks.org", uri.getHost());
        assertTrue(SourceHttp.allowed(uri));
        assertEquals("File:Photosynthesis en.svg", WikipediaClientTest.param(uri, "titles"));
        assertEquals("imageinfo", WikipediaClientTest.param(uri, "prop"));
        assertEquals("640", WikipediaClientTest.param(uri, "iiurlwidth"));
        assertEquals("5", WikipediaClientTest.param(uri, "maxlag"));
    }

    static JsonNode searchWithImage(String pageImage) throws IOException {
        return MAPPER.readTree("""
                {"query": {"pages": [{"pageid": 24544, "ns": 0, "title": "Photosynthesis", "index": 1, "pageimage": "%s"}]}}"""
                .formatted(pageImage));
    }

    @Test
    void addImageSendsOneRequestOnlyWhenThePageHasALeadImage() throws Exception {
        Optional<ReadingSource.Found> found = Optional.of(ReadingSource.Found.page(24544, "Photosynthesis", TEXT));

        WikipediaClientTest.FakeTransport none = new WikipediaClientTest.FakeTransport();
        JsonNode noImage = MAPPER.readTree("{\"query\": {\"pages\": [{\"pageid\": 24544, \"ns\": 0, \"title\": \"Photosynthesis\"}]}}");
        assertNull(CommonsImages.addImage(none, Source.WIKIPEDIA, noImage, found).orElseThrow().image());
        assertTrue(none.asked.isEmpty());
        assertTrue(CommonsImages.addImage(none, Source.WIKIPEDIA, noImage, Optional.empty()).isEmpty());
        assertTrue(none.asked.isEmpty());

        WikipediaClientTest.FakeTransport one = new WikipediaClientTest.FakeTransport()
                .reply(LearningWikiClientTest.fixture("commons-imageinfo-photosynthesis.json"));
        ReadingSource.Found withImage = CommonsImages.addImage(one, Source.WIKIPEDIA, searchWithImage("Photosynthesis_en.svg"), found)
                .orElseThrow();
        assertEquals(1, one.asked.size());
        assertEquals("en.wikipedia.org", one.asked.getFirst().getHost());
        assertEquals(THUMB, withImage.image().url());
        assertEquals("Photosynthesis", withImage.title());
    }

    @Test
    void aFailedLookupKeepsTheReadButSlowDownIsPassedOn() throws Exception {
        Optional<ReadingSource.Found> found = Optional.of(ReadingSource.Found.page(24544, "Photosynthesis", TEXT));
        WikipediaClientTest.FakeTransport broken = new WikipediaClientTest.FakeTransport().reply("not json");
        ReadingSource.Found kept = CommonsImages.addImage(broken, Source.WIKIPEDIA, searchWithImage("Photosynthesis_en.svg"), found)
                .orElseThrow();
        assertNull(kept.image());
        assertEquals("Photosynthesis", kept.title());

        WikipediaClientTest.FakeTransport busy = new WikipediaClientTest.FakeTransport();
        busy.replies.add(new SourceHttp.Reply(429, "120", ""));
        assertThrows(SourceHttp.RateLimitedException.class,
                () -> CommonsImages.addImage(busy, Source.WIKIPEDIA, searchWithImage("Photosynthesis_en.svg"), found));

        // a bad name in the search reply means no request at all
        WikipediaClientTest.FakeTransport unused = new WikipediaClientTest.FakeTransport();
        assertNull(CommonsImages.addImage(unused, Source.WIKIPEDIA, searchWithImage("../evil.jpg"), found).orElseThrow().image());
        assertFalse(unused.asked.iterator().hasNext());
    }
}
