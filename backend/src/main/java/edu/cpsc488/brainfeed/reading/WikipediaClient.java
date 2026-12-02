package edu.cpsc488.brainfeed.reading;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

/**
 * Finds the Wikipedia article for a topic and reads its opening paragraphs, using Wikipedia's
 * official API (api.php) instead of scraping pages. The API is how Wikimedia wants programs to
 * read the site, it hands back plain text, and the text is CC BY-SA, so we can show it with credit.
 *
 * <p>Security (SSRF, OWASP A10): the host is fixed in {@link #API_URL}. Topic names only ever go
 * in as URL-encoded query values, redirects aren't followed, and nobody can make us fetch a URL
 * they chose. Replies are capped at {@link #MAX_REPLY_BYTES} and treated like user input
 * ({@link ReadingText}).
 *
 * <p>Wikimedia rate-limits programs that ask too quickly (we got HTTP 429 after 9 quick requests
 * in testing), so only {@link ReadingRefresher} calls this, slowly and in the background.
 */
public class WikipediaClient {

    static final String API_URL = "https://en.wikipedia.org/w/api.php";
    // An intro is a few KB of JSON; five of them are well under this. Anything bigger is wrong.
    static final int MAX_REPLY_BYTES = 1_000_000;
    static final int SEARCH_RESULTS = 5;
    // HttpRequest.timeout only covers waiting for the headers, so the body has its own deadline.
    static final Duration BODY_TIMEOUT = Duration.ofSeconds(20);
    static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);
    static final Duration HEADERS_TIMEOUT = Duration.ofSeconds(10);
    // Seconds of database lag past which Wikimedia asks automated clients to come back later.
    // 5 is the value their API etiquette page suggests.
    static final String MAX_LAG_SECONDS = "5";
    // How long to wait after a 429 when Retry-After isn't a number of seconds, and the range any
    // wait is kept in (see retryAfter).
    static final Duration DEFAULT_RETRY_AFTER = Duration.ofMinutes(10);
    static final Duration MIN_RETRY_AFTER = Duration.ofMinutes(1);
    static final Duration MAX_RETRY_AFTER = Duration.ofHours(1);
    // Wikimedia's User-Agent format is name/version (contact) library; "Bot" says it's a program.
    static final String USER_AGENT_NAME = "BrainFeedBot/1.0";
    // closes replies that stall halfway, so the reading thread can't hang on one forever
    private static final ScheduledExecutorService WATCHDOG = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "wikipedia-watchdog");
        thread.setDaemon(true);
        return thread;
    });
    // MediaWiki's way to send several values in one parameter when a value could hold a "|"
    private static final char SEPARATOR = '\u001F';
    private static final Pattern NOT_WORD = Pattern.compile("[^\\p{L}\\p{N}+#]+");
    private static final Pattern QUALIFIER = Pattern.compile("\\s*\\([^)]*\\)\\s*$");
    private static final Pattern SAFE_CONTACT = Pattern.compile("^[\\x20-\\x7E]{1,200}$");
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** A page we found. pageId builds the link (https://en.wikipedia.org/?curid=), so no URL is stored. */
    public record Article(long pageId, String title, String extract) {
    }

    /** Wikipedia said to slow down (HTTP 429 or 503, or a maxlag or ratelimited error). */
    public static class RateLimitedException extends IOException {
        private static final long serialVersionUID = 1L;
        private final Duration retryAfter;

        /** Built by get() from the reply's Retry-After header. */
        RateLimitedException(Duration retryAfter) {
            super("Wikipedia asked us to slow down");
            this.retryAfter = retryAfter;
        }

        /** How long Wikipedia asked us to wait, kept between a minute and an hour. */
        public Duration retryAfter() {
            return retryAfter;
        }
    }

    /** Sends one GET and returns the status, the Retry-After header (or null) and the body. */
    interface Transport {
        Reply get(URI uri) throws IOException, InterruptedException;
    }

    /** One HTTP reply: the status code, the Retry-After header (null if none) and the body text. */
    record Reply(int status, String retryAfter, String body) {
    }

    private final Transport transport;

    /**
     * @param contact optional contact details (an email or a URL) for the User-Agent. Wikimedia's
     *                User-Agent policy asks programs to say who runs them, so they can get in touch
     *                instead of blocking us. Set WIKIPEDIA_CONTACT in .env.
     */
    public WikipediaClient(String contact) {
        this(paced(httpTransport(userAgent(contact)), MIN_GAP, Thread::sleep, System::nanoTime));
    }

    // Time between two requests. Wikimedia's limits (mediawiki.org "Wikimedia APIs/Rate limits")
    // are 10 requests a minute for clients it can't identify and 200 a minute with a proper
    // User-Agent. 7 seconds stays under the strict one, so we're never throttled even before
    // WIKIPEDIA_CONTACT is set. With 20 topics a run and a run every 10 minutes, the first fill of
    // ~150 topics takes about an hour and a half; after that only a few topics a day are due.
    static final Duration MIN_GAP = Duration.ofSeconds(7);

    /** Thread::sleep in production, so tests can check the pacing without waiting. */
    interface Sleeper {
        void sleep(long millis) throws InterruptedException;
    }

    /**
     * Wraps a transport so requests are at least {@code gap} apart, counted from when the last one
     * started. Synchronized, so it holds even if two threads ever share the client.
     */
    static Transport paced(Transport inner, Duration gap, Sleeper sleeper, java.util.function.LongSupplier nanoTime) {
        long gapNanos = gap.toNanos();
        long[] last = {Long.MIN_VALUE};
        return uri -> {
            synchronized (last) {
                long now = nanoTime.getAsLong();
                if (last[0] != Long.MIN_VALUE && now - last[0] < gapNanos) {
                    sleeper.sleep((gapNanos - (now - last[0]) + 999_999) / 1_000_000);
                }
                last[0] = nanoTime.getAsLong();
            }
            return inner.get(uri);
        };
    }

    /** Tests pass a fake transport, so nothing reaches the real Wikipedia. */
    WikipediaClient(Transport transport) {
        this.transport = transport;
    }

    /**
     * The article that best fits the topic, or empty if none clearly does. A sub-topic is searched
     * together with its subject ("Python Programming" finds the language, not the snake); a subject
     * is looked up by its exact title first. Either way the other method is the fallback.
     *
     * @throws RateLimitedException when Wikipedia asks us to wait
     * @throws IOException          when Wikipedia can't be reached or sends something unexpected
     */
    public Optional<Article> find(String topicName, String subjectName) throws IOException, InterruptedException {
        if (topicName == null || topicName.isBlank()) {
            return Optional.empty();
        }
        boolean subTopic = subjectName != null && !subjectName.isBlank();
        if (subTopic) {
            Optional<Article> found = bestSearchMatch(get(searchUri(topicName + " " + subjectName)), topicName);
            return found.isPresent() ? found : exactTitle(get(titleUri(topicName)), topicName);
        }
        Optional<Article> found = exactTitle(get(titleUri(topicName)), topicName);
        return found.isPresent() ? found : bestSearchMatch(get(searchUri(topicName)), topicName);
    }

    /**
     * The article with exactly this title (following redirects), for topics whose article is set
     * by hand in R__schema.sql. No search fallback: a set title that stops working should show
     * nothing rather than a guess.
     */
    public Optional<Article> findTitle(String title) throws IOException, InterruptedException {
        if (title == null || title.isBlank()) {
            return Optional.empty();
        }
        return exactTitle(get(titleUri(title)), title);
    }

    /** Sends a request and checks the reply. 429, 503, maxlag and ratelimited all mean "wait". */
    private JsonNode get(URI uri) throws IOException, InterruptedException {
        Reply reply = transport.get(uri);
        if (reply.status() == 429 || reply.status() == 503) {
            throw new RateLimitedException(retryAfter(reply.retryAfter()));
        }
        if (reply.status() != 200) {
            throw new IOException("Wikipedia returned HTTP " + reply.status());
        }
        JsonNode body;
        try {
            body = MAPPER.readTree(reply.body() == null ? "" : reply.body());
        } catch (IOException e) {
            // the parser's message would quote the reply into our logs
            throw new IOException("Wikipedia sent back something that isn't JSON");
        }
        if (body == null || body.isMissingNode()) {
            throw new IOException("Wikipedia sent back an empty reply");
        }
        // Wikipedia's servers are busy (we send maxlag, see baseParams), or we're over the rate
        // limit. Both mean "come back later".
        String errorCode = body.path("error").path("code").asText();
        if ("maxlag".equals(errorCode) || "ratelimited".equals(errorCode)) {
            throw new RateLimitedException(retryAfter(reply.retryAfter()));
        }
        if (body.has("error")) {
            throw new IOException("Wikipedia returned an error (" + ReadingText.title(body.path("error").path("code").asText("unknown")) + ")");
        }
        return body;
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

    // The opening section as plain text (no HTML to clean), and whether the page is a
    // disambiguation page ("Python may refer to:"), which is never worth showing.
    private static Map<String, String> baseParams() {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("action", "query");
        params.put("format", "json");
        params.put("formatversion", "2");
        params.put("prop", "extracts|pageprops");
        params.put("exintro", "1");
        params.put("explaintext", "1");
        params.put("exlimit", String.valueOf(SEARCH_RESULTS));
        params.put("ppprop", "disambiguation");
        // Wikimedia asks automated clients to back off when its database servers are lagging.
        params.put("maxlag", MAX_LAG_SECONDS);
        return params;
    }

    /** The api.php URL with every value URL-encoded, so a topic name can't add parameters. */
    private static URI uri(Map<String, String> params) {
        StringBuilder url = new StringBuilder(API_URL).append('?');
        params.forEach((key, value) -> url.append(key).append('=')
                .append(URLEncoder.encode(value, StandardCharsets.UTF_8)).append('&'));
        url.setLength(url.length() - 1);
        return URI.create(url.toString());
    }

    /**
     * The first usable page of an exact-title lookup, preferring the spelling asked for. We ask
     * for "Red Dwarf" and "Red dwarf" together, and those can be different articles (a TV show and
     * a star); title lookups come back in no promised order, so the exact one is picked first.
     */
    static Optional<Article> exactTitle(JsonNode body, String wantedTitle) {
        List<JsonNode> pages = pages(body);
        pages.sort(Comparator.comparing(page -> !page.path("title").asText("").equals(wantedTitle)));
        for (JsonNode page : pages) {
            Optional<Article> article = usable(page);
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
    static Optional<Article> bestSearchMatch(JsonNode body, String topicName) {
        String wanted = matchKey(topicName);
        for (JsonNode page : pages(body)) {
            if (!matchKey(page.path("title").asText("")).equals(wanted)) {
                continue;
            }
            Optional<Article> article = usable(page);
            if (article.isPresent()) {
                return article;
            }
        }
        return Optional.empty();
    }

    // Search results come back in no particular order; "index" is their rank.
    private static List<JsonNode> pages(JsonNode body) {
        List<JsonNode> pages = new ArrayList<>();
        body.path("query").path("pages").forEach(pages::add);
        pages.sort(Comparator.comparingInt(page -> page.path("index").asInt(Integer.MAX_VALUE)));
        return pages;
    }

    /** The page as an Article, or empty for a missing or disambiguation page, a non-article or a stub. */
    private static Optional<Article> usable(JsonNode page) {
        if (page.path("missing").asBoolean(false) || page.path("invalid").asBoolean(false)
                || page.path("pageprops").has("disambiguation") || page.path("ns").asInt(-1) != 0) {
            return Optional.empty();
        }
        long pageId = page.path("pageid").asLong(0);
        String title = ReadingText.title(page.path("title").asText(""));
        String extract = ReadingText.extract(page.path("extract").asText(""));
        if (pageId <= 0 || title.isEmpty() || extract.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new Article(pageId, title, extract));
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

    /**
     * How long to wait after a 429. Retry-After is either seconds or a date; we only read seconds
     * and otherwise wait {@link #DEFAULT_RETRY_AFTER}. Kept between {@link #MIN_RETRY_AFTER} and
     * {@link #MAX_RETRY_AFTER}, so a strange value can neither make us hammer the site nor stop us
     * for days.
     */
    static Duration retryAfter(String header) {
        long seconds = DEFAULT_RETRY_AFTER.toSeconds();
        if (header != null) {
            try {
                seconds = Long.parseLong(header.strip());
            } catch (NumberFormatException e) {
                // a date, or junk: use the default
            }
        }
        return Duration.ofSeconds(Math.clamp(seconds, MIN_RETRY_AFTER.toSeconds(), MAX_RETRY_AFTER.toSeconds()));
    }

    /**
     * The User-Agent Wikimedia asks for: the app's name, plus contact details if they're set. A
     * contact with characters that don't belong in a header is left out rather than sent.
     */
    static String userAgent(String contact) {
        String agent = USER_AGENT_NAME + " (educational learning app";
        if (contact != null && SAFE_CONTACT.matcher(contact.strip()).matches()) {
            agent += "; " + contact.strip();
        }
        return agent + ") java.net.http";
    }

    /**
     * The reply as text, unzipped if needed. The cap counts the unzipped size, so a small zipped
     * reply that unzips to gigabytes (a "zip bomb") is refused instead of filling the memory.
     * {@code raw} is always closed, even when it isn't valid gzip and unzipping can't even start,
     * so the connection behind it is given back.
     */
    static String readBody(InputStream raw, boolean gzip) throws IOException {
        try (raw; InputStream in = gzip ? new GZIPInputStream(raw) : raw) {
            byte[] bytes = in.readNBytes(MAX_REPLY_BYTES + 1);
            if (bytes.length > MAX_REPLY_BYTES) {
                throw new IOException("Wikipedia's reply was too large");
            }
            return new String(bytes, StandardCharsets.UTF_8);
        }
    }

    /** The real HTTP transport: no redirects, gzip asked for, and a watchdog for stalled bodies. */
    private static Transport httpTransport(String userAgent) {
        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(CONNECT_TIMEOUT)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        return uri -> {
            HttpRequest request = HttpRequest.newBuilder(uri)
                    .timeout(HEADERS_TIMEOUT)
                    .header("Accept", "application/json")
                    // Wikimedia asks for it; Java's client doesn't unzip by itself (see readBody)
                    .header("Accept-Encoding", "gzip")
                    .header("User-Agent", userAgent)
                    .GET()
                    .build();
            HttpResponse<InputStream> response;
            try {
                response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
            } catch (IOException e) {
                throw new IOException("Wikipedia request failed: " + e.getClass().getSimpleName());
            }
            boolean gzip = response.headers().firstValue("Content-Encoding").orElse("").equalsIgnoreCase("gzip");
            InputStream body = response.body();
            // Closing the stream makes a read that's stuck waiting throw, which ends up as an
            // IOException like any other failed request.
            ScheduledFuture<?> deadline = WATCHDOG.schedule(() -> {
                try {
                    body.close();
                } catch (IOException e) {
                    // already closed
                }
            }, BODY_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
            try {
                return new Reply(response.statusCode(),
                        response.headers().firstValue("Retry-After").orElse(null),
                        readBody(body, gzip));
            } finally {
                deadline.cancel(false);
            }
        };
    }
}
