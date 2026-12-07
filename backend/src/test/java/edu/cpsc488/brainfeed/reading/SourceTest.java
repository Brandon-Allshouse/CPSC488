package edu.cpsc488.brainfeed.reading;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.URI;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// The allow-list of sources: the only hosts we contact and the only links we build.
class SourceTest {

    @Test
    void onlyTheFiveApiHostsAreAllowed() {
        assertEquals(Set.of("en.wikipedia.org", "en.wikibooks.org", "en.wikiversity.org", "export.arxiv.org",
                "api.openalex.org"), Source.API_HOSTS);
        // pictures are loaded by the browser, never by us
        assertFalse(SourceHttp.allowed(URI.create("https://upload.wikimedia.org/wikipedia/commons/a/ab/X.jpg")));
        assertFalse(SourceHttp.allowed(URI.create("https://commons.wikimedia.org/w/api.php")));
        assertTrue(SourceHttp.allowed(URI.create("https://api.openalex.org/works?filter=x")));
        assertTrue(SourceHttp.allowed(URI.create("https://en.wikibooks.org/w/api.php?action=query")));
        assertFalse(SourceHttp.allowed(URI.create("http://en.wikibooks.org/w/api.php")));
        assertFalse(SourceHttp.allowed(URI.create("https://en.wikibooks.org.evil.example.com/w/api.php")));
        assertFalse(SourceHttp.allowed(URI.create("https://en.wikibooks.org:8443/w/api.php")));
        assertFalse(SourceHttp.allowed(URI.create("https://user@en.wikibooks.org/w/api.php")));
        assertFalse(SourceHttp.allowed(URI.create("https://169.254.169.254/latest/meta-data")));
        assertFalse(SourceHttp.allowed(URI.create("https://localhost/")));
    }

    @Test
    void theRealTransportRefusesOtherHostsBeforeSendingAnything() {
        SourceHttp.Transport transport = SourceHttp.httpTransport(SourceHttp.userAgent(null));
        IOException e = assertThrows(IOException.class, () -> transport.get(URI.create("https://127.0.0.1/admin")));
        assertFalse(e.getMessage().contains("127.0.0.1"));
        // the same with an API key: the key can't be sent anywhere else either
        SourceHttp.Transport keyed = SourceHttp.httpTransport(SourceHttp.userAgent(null), "testkey123");
        IOException keyedError = assertThrows(IOException.class, () -> keyed.get(URI.create("https://example.com/")));
        assertFalse(keyedError.getMessage().contains("testkey123"));
    }

    @Test
    void linksAreBuiltFromTheFixedSiteAndACheckedId() {
        assertEquals("https://en.wikipedia.org/?curid=18831", Source.WIKIPEDIA.link(18831L, null));
        assertEquals("https://en.wikibooks.org/?curid=575", Source.WIKIBOOKS.link(575L, null));
        assertEquals("https://en.wikiversity.org/?curid=2650", Source.WIKIVERSITY.link(2650L, null));
        assertEquals("https://arxiv.org/abs/1312.3824", Source.ARXIV.link(null, "1312.3824"));
        assertEquals("https://arxiv.org/abs/hep-th/9812234", Source.ARXIV.link(null, "hep-th/9812234"));
        assertEquals("https://arxiv.org/abs/math.GT/0309136", Source.ARXIV.link(null, "math.GT/0309136"));
        // anything else gets no link rather than a wrong one
        assertNull(Source.WIKIBOOKS.link(null, "575"));
        assertNull(Source.WIKIBOOKS.link(0L, null));
        assertNull(Source.ARXIV.link(5L, null));
        assertNull(Source.ARXIV.link(null, "../../evil"));
        assertNull(Source.ARXIV.link(null, "1312.3824?x=1"));
        assertNull(Source.ARXIV.link(null, "javascript:alert(1)"));
        assertEquals("https://openalex.org/works/W4250109367", Source.OPENALEX.link(null, "W4250109367"));
        assertNull(Source.OPENALEX.link(null, "w4250109367"));
        assertNull(Source.OPENALEX.link(null, "W123/../../x"));
        assertNull(Source.OPENALEX.link(null, "1312.3824"));
        assertNull(Source.OPENALEX.link(5L, null));
    }

    @Test
    void openAlexRowsUseTheirOwnLicenseAndTheOthersTheirSources() {
        assertEquals(Source.License.CC_BY_SA, Source.WIKIPEDIA.licenseFor(null).orElseThrow());
        assertEquals(Source.License.CC0, Source.ARXIV.licenseFor("cc-by").orElseThrow());
        assertEquals("CC BY", Source.OPENALEX.licenseFor("cc-by").orElseThrow().label());
        assertEquals("https://creativecommons.org/licenses/by/4.0/", Source.OPENALEX.licenseFor("cc-by").orElseThrow().url());
        assertEquals("CC BY-SA", Source.OPENALEX.licenseFor("cc-by-sa").orElseThrow().label());
        assertEquals(Source.License.CC0, Source.OPENALEX.licenseFor("cc0").orElseThrow());
        assertEquals("Public domain", Source.OPENALEX.licenseFor("public-domain").orElseThrow().label());
        // no license we know: not shown at all
        assertTrue(Source.OPENALEX.licenseFor(null).isEmpty());
        assertTrue(Source.OPENALEX.licenseFor("cc-by-nc").isEmpty());
        for (String code : Source.OPENALEX_LICENSES) {
            assertTrue(Source.OPENALEX.licenseFor(code).isPresent());
        }
    }

    @Test
    void onlyTheWikisShareWikimediasPaceAndOnlyArxivAndOpenAlexLinkByKey() {
        assertTrue(Source.WIKIPEDIA.wikimedia());
        assertTrue(Source.WIKIVERSITY.wikimedia());
        assertFalse(Source.ARXIV.wikimedia());
        assertFalse(Source.OPENALEX.wikimedia());
        assertTrue(Source.OPENALEX.keyed());
        assertTrue(Source.ARXIV.keyed());
        assertFalse(Source.WIKIBOOKS.keyed());
    }

    @Test
    void eachSourceSaysWhoToCreditAndUnderWhichLicense() {
        for (Source source : Source.values()) {
            assertFalse(source.displayName().isBlank());
            assertTrue(source.license().url().startsWith("https://creativecommons.org/"));
        }
        assertEquals("CC0 1.0", Source.ARXIV.license().label());
        assertEquals("CC BY-SA 4.0", Source.WIKIBOOKS.license().label());
    }

    @Test
    void idsRoundTripAndUnknownOnesAreRefused() {
        for (Source source : Source.values()) {
            assertEquals(source, Source.fromId(source.id()).orElseThrow());
        }
        assertTrue(Source.fromId("example").isEmpty());
        assertTrue(Source.fromId(null).isEmpty());
    }

    @Test
    void theSettingPicksSourcesAndIgnoresUnknownNames() {
        assertEquals(EnumSet.allOf(Source.class), ReadingSources.enabledSources(null));
        assertEquals(EnumSet.allOf(Source.class), ReadingSources.enabledSources(" "));
        assertEquals(EnumSet.of(Source.WIKIPEDIA, Source.ARXIV), ReadingSources.enabledSources("arxiv, Wikipedia,example.com"));
        List<ReadingSource> built = ReadingSources.build("wikibooks,wikiversity", null, null);
        assertEquals(List.of(Source.WIKIBOOKS, Source.WIKIVERSITY), built.stream().map(ReadingSource::source).toList());
        assertEquals(EnumSet.of(Source.OPENALEX), ReadingSources.enabledSources("OpenAlex"));
        // a broken key is ignored (OpenAlex is used without one), never an error
        List<ReadingSource> openAlex = ReadingSources.build("openalex", null, "not a key\r\nX-Evil: 1");
        assertEquals(List.of(Source.OPENALEX), openAlex.stream().map(ReadingSource::source).toList());
    }
}
