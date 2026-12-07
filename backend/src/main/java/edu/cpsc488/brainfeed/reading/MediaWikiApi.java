package edu.cpsc488.brainfeed.reading;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What Wikipedia, Wikibooks and Wikiversity have in common: they all run MediaWiki, whose official
 * API (api.php) hands back page openings as plain text through the TextExtracts extension, so
 * there's no HTML to scrape or clean.
 */
final class MediaWikiApi {

    // Seconds of database lag past which Wikimedia asks automated clients to come back later.
    // 5 is the value their API etiquette page suggests.
    static final String MAX_LAG_SECONDS = "5";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** Static helpers only. */
    private MediaWikiApi() {
    }

    /** The API address of a wiki source, on its fixed host. */
    static String apiUrl(Source source) {
        return "https://" + source.apiHost() + "/w/api.php";
    }

    /**
     * The parameters every query starts with: the opening section as plain text, whether a page
     * is a disambiguation page (never worth showing), the name of its lead picture if that's a
     * free file (pilicense=free; CommonsImages checks the license again), and maxlag, which
     * Wikimedia asks automated clients to send so they back off when its database servers are
     * lagging.
     */
    static Map<String, String> baseParams(int pages) {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("action", "query");
        params.put("format", "json");
        params.put("formatversion", "2");
        params.put("prop", "extracts|pageprops|pageimages");
        params.put("exintro", "1");
        params.put("explaintext", "1");
        params.put("exlimit", String.valueOf(pages));
        params.put("ppprop", "disambiguation");
        params.put("piprop", "name");
        params.put("pilicense", "free");
        params.put("pilimit", String.valueOf(pages));
        params.put("maxlag", MAX_LAG_SECONDS);
        return params;
    }

    /** The api.php URL with every value URL-encoded, so a topic name can't add parameters. */
    static URI uri(String apiUrl, Map<String, String> params) {
        StringBuilder url = new StringBuilder(apiUrl).append('?');
        params.forEach((key, value) -> url.append(key).append('=')
                .append(URLEncoder.encode(value, StandardCharsets.UTF_8)).append('&'));
        url.setLength(url.length() - 1);
        return URI.create(url.toString());
    }

    /**
     * Sends a request and checks the reply. 429, 503, maxlag and ratelimited all mean "wait".
     * Error messages never quote the reply, which could put anything into our logs.
     */
    static JsonNode get(SourceHttp.Transport transport, URI uri, String site) throws IOException, InterruptedException {
        SourceHttp.Reply reply = transport.get(uri);
        if (reply.status() == 429 || reply.status() == 503) {
            throw new SourceHttp.RateLimitedException(site, SourceHttp.retryAfter(reply.retryAfter()));
        }
        if (reply.status() != 200) {
            throw new IOException(site + " returned HTTP " + reply.status());
        }
        JsonNode body;
        try {
            body = MAPPER.readTree(reply.body() == null ? "" : reply.body());
        } catch (IOException e) {
            // the parser's message would quote the reply into our logs
            throw new IOException(site + " sent back something that isn't JSON");
        }
        if (body == null || body.isMissingNode()) {
            throw new IOException(site + " sent back an empty reply");
        }
        String errorCode = body.path("error").path("code").asText();
        if ("maxlag".equals(errorCode) || "ratelimited".equals(errorCode)) {
            throw new SourceHttp.RateLimitedException(site, SourceHttp.retryAfter(reply.retryAfter()));
        }
        if (body.has("error")) {
            throw new IOException(site + " returned an error (" + ReadingText.title(body.path("error").path("code").asText("unknown")) + ")");
        }
        return body;
    }

    /** The pages of a query reply, best search result first ("index" is the rank). */
    static List<JsonNode> pages(JsonNode body) {
        List<JsonNode> pages = new ArrayList<>();
        body.path("query").path("pages").forEach(pages::add);
        pages.sort(Comparator.comparingInt(page -> page.path("index").asInt(Integer.MAX_VALUE)));
        return pages;
    }

    /** True for a real article-space page that isn't missing or a disambiguation page. */
    static boolean isContentPage(JsonNode page) {
        return !page.path("missing").asBoolean(false) && !page.path("invalid").asBoolean(false)
                && !page.path("pageprops").has("disambiguation") && page.path("ns").asInt(-1) == 0
                && page.path("pageid").asLong(0) > 0;
    }
}
