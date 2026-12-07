package edu.cpsc488.brainfeed.reading;

import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.net.URI;
import java.text.Normalizer;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Finds the Wikipedia article for a topic and reads its opening paragraphs, using Wikipedia's
 * official API (api.php) instead of scraping pages. The API is how Wikimedia wants programs to
 * read the site, it hands back plain text, and the text is CC BY-SA, so we can show it with credit.
 *
 * <p>Security (SSRF, OWASP A10): the host is fixed in {@link #API_URL} (and SourceHttp only allows
 * the hosts in {@link Source}). Topic names only ever go in as URL-encoded query values,
 * redirects aren't followed, and nobody can make us fetch a URL they chose. Replies are capped
 * (SourceHttp.MAX_REPLY_BYTES) and treated like user input ({@link ReadingText}).
 *
 * <p>Wikimedia rate-limits programs that ask too quickly (we got HTTP 429 after 9 quick requests
 * in testing), so only {@link ReadingRefresher} calls this, slowly and in the background.
 */
public class WikipediaClient implements ReadingSource {

    /**
     * The version of how a page is picked (Source.pickerVersion). 2 added the lead picture, so
     * raising it gave every stored article its picture within a few runs, at the usual pace.
     */
    static final int PICKER_VERSION = 2;
    static final String API_URL = MediaWikiApi.apiUrl(Source.WIKIPEDIA);
    static final int SEARCH_RESULTS = 5;
    // Time between two requests to any Wikimedia wiki. Wikimedia's limits (mediawiki.org
    // "Wikimedia APIs/Rate limits") are 10 requests a minute for clients it can't identify and 200
    // a minute with a proper User-Agent. 7 seconds stays under the strict one, so we're never
    // throttled even before WIKIPEDIA_CONTACT is set. App gives Wikipedia, Wikibooks and
    // Wikiversity one shared transport paced this way, so together they still stay under it.
    static final Duration MIN_GAP = Duration.ofSeconds(7);
    // MediaWiki's way to send several values in one parameter when a value could hold a "|"
    private static final char SEPARATOR = '\u001F';
    private static final Pattern NOT_WORD = Pattern.compile("[^\\p{L}\\p{N}+#]+");
    private static final Pattern QUALIFIER = Pattern.compile("\\s*\\([^)]*\\)\\s*$");

    private final SourceHttp.Transport transport;

    /**
     * App passes the shared Wikimedia transport (SourceHttp, paced {@link #MIN_GAP} apart); tests
     * pass a fake one, so nothing reaches the real Wikipedia.
     */
    WikipediaClient(SourceHttp.Transport transport) {
        this.transport = transport;
    }

    @Override
    public Source source() {
        return Source.WIKIPEDIA;
    }

    /** Topics with an article title set by hand are looked up by it, the rest by name and subject. */
    @Override
    public Optional<Found> find(ReadingRepository.DueTopic topic) throws IOException, InterruptedException {
        return topic.wikipediaTitle() != null ? findTitle(topic.wikipediaTitle()) : find(topic.name(), topic.subjectName());
    }

    /**
     * The article that best fits the topic, or empty if none clearly does. A sub-topic is searched
     * together with its subject ("Python Programming" finds the language, not the snake); a subject
     * is looked up by its exact title first. Either way the other method is the fallback.
     *
     * @throws SourceHttp.RateLimitedException when Wikipedia asks us to wait
     * @throws IOException          when Wikipedia can't be reached or sends something unexpected
     */
    public Optional<Found> find(String topicName, String subjectName) throws IOException, InterruptedException {
        if (topicName == null || topicName.isBlank()) {
            return Optional.empty();
        }
        boolean subTopic = subjectName != null && !subjectName.isBlank();
        if (subTopic) {
            JsonNode search = get(searchUri(topicName + " " + subjectName));
            Optional<Found> found = bestSearchMatch(search, topicName);
            if (found.isPresent()) {
                return withImage(search, found);
            }
            JsonNode exact = get(titleUri(topicName));
            return withImage(exact, exactTitle(exact, topicName));
        }
        JsonNode exact = get(titleUri(topicName));
        Optional<Found> found = exactTitle(exact, topicName);
        if (found.isPresent()) {
            return withImage(exact, found);
        }
        JsonNode search = get(searchUri(topicName));
        return withImage(search, bestSearchMatch(search, topicName));
    }

    /**
     * The article with exactly this title (following redirects), for topics whose article is set
     * by hand in R__schema.sql. No search fallback: a set title that stops working should show
     * nothing rather than a guess.
     */
    public Optional<Found> findTitle(String title) throws IOException, InterruptedException {
        if (title == null || title.isBlank()) {
            return Optional.empty();
        }
        JsonNode exact = get(titleUri(title));
        return withImage(exact, exactTitle(exact, title));
    }

    /** The found article with its lead picture, if it has a free one (see CommonsImages). */
    private Optional<Found> withImage(JsonNode reply, Optional<Found> found) throws IOException, InterruptedException {
        return CommonsImages.addImage(transport, Source.WIKIPEDIA, reply, found);
    }

    /** Sends a request and checks the reply (see MediaWikiApi.get). */
    private JsonNode get(URI uri) throws IOException, InterruptedException {
        return MediaWikiApi.get(transport, uri, "Wikipedia");
    }

    /**
     * Looks up the topic name as a title, also in sentence case ("First Aid" -> "First aid", since
     * titles are case-sensitive after the first letter). Wikipedia follows redirects for us
     * ("Oceans" -> "Ocean"), and those redirects were made by its editors, so they're trusted.
     */
    static URI titleUri(String topicName) {
        Map<String, String> params = baseParams();
        String sentenceCase = sentenceCase(topicName);
        params.put("titles", sentenceCase.equals(topicName)
                ? topicName
                : SEPARATOR + topicName + SEPARATOR + sentenceCase);
        params.put("redirects", "1");
        return uri(params);
    }

    /** A full-text search for the query: the top SEARCH_RESULTS articles with their openings. */
    static URI searchUri(String query) {
        Map<String, String> params = baseParams();
        params.put("generator", "search");
        params.put("gsrsearch", query);
        params.put("gsrlimit", String.valueOf(SEARCH_RESULTS));
        // articles only, not talk pages or user pages
        params.put("gsrnamespace", "0");
        return uri(params);
    }

    private static Map<String, String> baseParams() {
        return MediaWikiApi.baseParams(SEARCH_RESULTS);
    }

    private static URI uri(Map<String, String> params) {
        return MediaWikiApi.uri(API_URL, params);
    }

    /**
     * The first usable page of an exact-title lookup, preferring the spelling asked for. We ask
     * for "Red Dwarf" and "Red dwarf" together, and those can be different articles (a TV show and
     * a star); title lookups come back in no promised order, so the exact one is picked first.
     */
    static Optional<Found> exactTitle(JsonNode body, String wantedTitle) {
        List<JsonNode> pages = pages(body);
        pages.sort(Comparator.comparing(page -> !page.path("title").asText("").equals(wantedTitle)));
        for (JsonNode page : pages) {
            Optional<Found> article = usable(page);
            if (article.isPresent()) {
                return article;
            }
        }
        return Optional.empty();
    }

    /**
     * The highest-ranked search result whose title is the topic itself, ignoring case, plurals and
     * a "(qualifier)". Search alone isn't enough: "Weather and Climate" returned "Extreme weather",
     * and showing a wrong article is worse than showing none.
     */
    static Optional<Found> bestSearchMatch(JsonNode body, String topicName) {
        String wanted = matchKey(topicName);
        for (JsonNode page : pages(body)) {
            if (!matchKey(page.path("title").asText("")).equals(wanted)) {
                continue;
            }
            Optional<Found> article = usable(page);
            if (article.isPresent()) {
                return article;
            }
        }
        return Optional.empty();
    }

    private static List<JsonNode> pages(JsonNode body) {
        return MediaWikiApi.pages(body);
    }

    /** The page as a Found, or empty for a missing or disambiguation page, a non-article or a stub. */
    private static Optional<Found> usable(JsonNode page) {
        if (!MediaWikiApi.isContentPage(page)) {
            return Optional.empty();
        }
        long pageId = page.path("pageid").asLong(0);
        String title = ReadingText.title(page.path("title").asText(""));
        String extract = ReadingText.extract(page.path("extract").asText(""));
        if (pageId <= 0 || title.isEmpty() || extract.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(Found.page(pageId, title, extract));
    }

    /** "Python (programming language)" and "python" both become "python"; "Oceans" becomes "ocean". */
    static String matchKey(String title) {
        String base = QUALIFIER.matcher(Normalizer.normalize(title, Normalizer.Form.NFKC)).replaceAll("");
        String key = NOT_WORD.matcher(base.toLowerCase(Locale.ROOT)).replaceAll(" ").strip();
        // "Databases" and "Database" are the same topic; "Physics" and "Physic" are not, but no
        // article is titled "Physic", so the only cost is a rare miss.
        return key.length() > 3 && key.endsWith("s") ? key.substring(0, key.length() - 1) : key;
    }

    /** Lower-cases all but the first character (a whole code point, so emoji aren't split). */
    static String sentenceCase(String name) {
        if (name.isEmpty()) {
            return name;
        }
        int first = name.offsetByCodePoints(0, 1);
        return name.substring(0, first) + name.substring(first).toLowerCase(Locale.ROOT);
    }
}
