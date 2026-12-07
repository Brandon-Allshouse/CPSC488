package edu.cpsc488.brainfeed.reading;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Finds an open-access research work about a topic on OpenAlex, the free index of the world's
 * research (any field, not only science), and keeps its abstract, through OpenAlex's official API
 * (api.openalex.org/works).
 *
 * <p>Which works: sub-topics only (research on "Math" as a whole isn't a read), searched by the
 * topic's name in titles, with its subject as the relevance hint ("Python" under Programming). The
 * search itself only lets through works that are open access, have an abstract, are under CC BY,
 * CC BY-SA, CC0 or public domain, aren't retracted or front matter, are in English and have been
 * cited at least {@link #MIN_CITATIONS} times (which keeps out spam and most predatory
 * journals). Of the first {@link #RESULTS}, the title must contain the topic's words, and the
 * best by relevance plus citations wins.
 *
 * <p>Licensing: OpenAlex's data is CC0, but an abstract is its authors' text, so each row keeps
 * its work's own license and authors, and the card credits them (CC BY asks for that).
 *
 * <p>Security: the host is fixed ({@link Source#OPENALEX}); the topic and subject go in as
 * URL-encoded values with everything but letters, digits and spaces taken out, so they can't add
 * a filter, an operator or a parameter. The abstract comes as an "inverted index" (word -> its
 * positions), which is untrusted input like any reply: it's rebuilt with caps on words, positions
 * and word length, and a malformed one (a position used twice, negative or huge numbers) is
 * skipped. The work id must look like one ({@link Source#OPENALEX_ID}) before a link is built
 * from it.
 *
 * <p>Rate limits (help.openalex.org, "Rate limits and authentication", checked 2026-12-06): no key
 * is needed, but without one every program on the same IP address shares $0.10 a day, and a
 * search costs $0.001, so about 100 a day. A free key (OPENALEX_API_KEY) has its own $1 a day. We
 * stay well below either with a daily cap of our own ({@link #DAILY_LIMIT_WITHOUT_KEY},
 * {@link #DAILY_LIMIT_WITH_KEY}) and one request every {@link #MIN_GAP} (they allow 10 a second).
 */
public class OpenAlexClient implements ReadingSource {

    /** The version of the rules above (Source.pickerVersion). Raise it whenever they change. */
    static final int PICKER_VERSION = 1;
    static final String API_URL = "https://" + Source.OPENALEX.apiHost() + "/works";
    // OpenAlex allows 10 requests a second; one every 2 seconds is nowhere near that.
    static final Duration MIN_GAP = Duration.ofSeconds(2);
    // Under half of the ~100 searches a day the keyless budget buys, which is shared with anything
    // else on the same IP address, and under a third of what a free key's $1 buys.
    static final int DAILY_LIMIT_WITHOUT_KEY = 40;
    static final int DAILY_LIMIT_WITH_KEY = 300;
    static final int RESULTS = 10;
    static final int MIN_CITATIONS = 10;
    // The rebuilt abstract only needs to fill ReadingText.MAX_EXTRACT (700 characters, ~120
    // words), so positions past this are ignored; a reply with more distinct words or positions
    // than these caps isn't a real abstract and is skipped.
    static final int MAX_WORDS = 400;
    static final int MAX_INDEX_ENTRIES = 5000;
    static final int MAX_POSITIONS = 20000;
    static final int MAX_WORD_LENGTH = 100;
    static final int MAX_AUTHORS_SHOWN = 3;
    static final int MAX_AUTHOR = 60;
    static final int MAX_AUTHORS = 200;
    // the fields we read, so the reply stays small
    static final String FIELDS = "id,display_name,publication_year,cited_by_count,is_retracted,is_paratext,"
            + "best_oa_location,authorships,abstract_inverted_index,relevance_score";
    private static final String FILTERS = ",open_access.is_oa:true,has_abstract:true,is_retracted:false,"
            + "is_paratext:false,language:en,type:article|review|book|book-chapter,"
            + "best_oa_location.license:cc-by|cc-by-sa|cc0|public-domain,cited_by_count:>" + (MIN_CITATIONS - 1);
    private static final String WORK_PREFIX = "https://openalex.org/";
    // An API key is a token: these characters only (RFC 6750's token68), so it can't break the header.
    private static final Pattern KEY = Pattern.compile("^[A-Za-z0-9._~+/=-]{8,200}$");
    private static final Pattern NOT_QUERY_SAFE = Pattern.compile("[^\\p{L}\\p{N} ]+");
    // Some abstracts start with the word "Abstract" or keep JATS/HTML tags.
    private static final Pattern ABSTRACT_LABEL = Pattern.compile("^(?i)(?:abstract|summary)[\\s.:—-]+");
    private static final Pattern TAG = Pattern.compile("<[^>]{0,200}>");
    // TeX markup can't be shown as plain text (the same rule as ArxivClient)
    private static final Pattern TEX = Pattern.compile("[$\\\\{}^_]");
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final SourceHttp.Transport transport;
    private final int dailyLimit;
    private final Clock clock;
    private LocalDate day;
    private int sentToday;

    /**
     * App passes OpenAlex's own paced transport (with the key in its header, if there is one);
     * tests pass a fake one.
     */
    OpenAlexClient(SourceHttp.Transport transport, boolean hasKey) {
        this(transport, hasKey ? DAILY_LIMIT_WITH_KEY : DAILY_LIMIT_WITHOUT_KEY, Clock.systemUTC());
    }

    /** Tests set the daily limit and the clock. */
    OpenAlexClient(SourceHttp.Transport transport, int dailyLimit, Clock clock) {
        this.transport = transport;
        this.dailyLimit = dailyLimit;
        this.clock = clock;
    }

    @Override
    public Source source() {
        return Source.OPENALEX;
    }

    /** The key, stripped, if it looks like one; otherwise null (and OpenAlex is used without a key). */
    static String validKey(String key) {
        if (key == null) {
            return null;
        }
        String stripped = key.strip();
        return KEY.matcher(stripped).matches() ? stripped : null;
    }

    /** The best open-access work's abstract for a sub-topic, or empty. Subjects are skipped without a request. */
    @Override
    public Optional<Found> find(ReadingRepository.DueTopic topic) throws IOException, InterruptedException {
        if (topic.subjectName() == null || topic.subjectName().isBlank()) {
            return Optional.empty();
        }
        String phrase = phrase(topic.name());
        if (phrase.isEmpty()) {
            return Optional.empty();
        }
        countRequest();
        SourceHttp.Reply reply = transport.get(searchUri(phrase, phrase(topic.subjectName())));
        if (reply.status() == 429 || reply.status() == 503) {
            throw new SourceHttp.RateLimitedException("OpenAlex", SourceHttp.retryAfter(reply.retryAfter()));
        }
        if (reply.status() != 200) {
            throw new IOException("OpenAlex returned HTTP " + reply.status());
        }
        JsonNode body;
        try {
            body = MAPPER.readTree(reply.body() == null ? "" : reply.body());
        } catch (IOException e) {
            // the parser's message would quote the reply into our logs
            throw new IOException("OpenAlex sent back something that isn't JSON");
        }
        if (body == null || !body.path("results").isArray()) {
            throw new IOException("OpenAlex sent back a reply without results");
        }
        return pick(body, topic.name());
    }

    /**
     * Counts one more request today, or says to wait until tomorrow (UTC, when OpenAlex's budget
     * resets) once today's cap is used up. The topics not looked up stay due for then.
     */
    private synchronized void countRequest() throws SourceHttp.RateLimitedException {
        LocalDate today = LocalDate.now(clock.withZone(ZoneOffset.UTC));
        if (!today.equals(day)) {
            day = today;
            sentToday = 0;
        }
        if (sentToday >= dailyLimit) {
            Duration untilTomorrow = Duration.between(clock.instant(), today.plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC));
            throw new SourceHttp.RateLimitedException("OpenAlex (our daily cap)", untilTomorrow);
        }
        sentToday++;
    }

    /** Letters, digits and single spaces, lower-cased (so "AND"/"OR"/"NOT" are just words). */
    static String phrase(String name) {
        if (name == null) {
            return "";
        }
        return NOT_QUERY_SAFE.matcher(name).replaceAll(" ").replaceAll("\\s+", " ").strip().toLowerCase(Locale.ROOT);
    }

    /** Works with the topic in their title that pass the filters in the class comment, most relevant first. */
    static URI searchUri(String topicPhrase, String subjectPhrase) {
        StringBuilder url = new StringBuilder(API_URL)
                .append("?filter=").append(encode("title.search:" + topicPhrase + FILTERS));
        if (!subjectPhrase.isEmpty()) {
            url.append("&search=").append(encode(subjectPhrase));
        }
        url.append("&per_page=").append(RESULTS).append("&select=").append(encode(FIELDS));
        return URI.create(url.toString());
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    /**
     * The best usable work in a reply: the title holds every word of the topic's name, and of
     * those the highest relevance plus 5 points per tenfold citations (a well-cited work beats a
     * slightly more relevant one nobody read).
     */
    static Optional<Found> pick(JsonNode body, String topicName) {
        List<String> words = LearningWikiClient.words(topicName == null ? "" : topicName);
        if (words.isEmpty()) {
            return Optional.empty();
        }
        Found best = null;
        double bestScore = Double.NEGATIVE_INFINITY;
        int seen = 0;
        for (JsonNode work : body.path("results")) {
            if (++seen > RESULTS) {
                break;
            }
            Optional<Found> found = usable(work);
            if (found.isEmpty() || !LearningWikiClient.containsAll(found.get().title(), words)) {
                continue;
            }
            double score = work.path("relevance_score").asDouble(0)
                    + 5 * Math.log10(1 + Math.max(0, work.path("cited_by_count").asLong(0)));
            if (score > bestScore) {
                bestScore = score;
                best = found.get();
            }
        }
        return Optional.ofNullable(best);
    }

    /** One work as a Found, or empty if any part of it isn't what we keep (see the class comment). */
    static Optional<Found> usable(JsonNode work) {
        String id = workId(work.path("id").asText(""));
        String license = work.path("best_oa_location").path("license").asText("");
        if (id == null || work.path("is_retracted").asBoolean(true) || work.path("is_paratext").asBoolean(true)
                || !Source.OPENALEX_LICENSES.contains(license)
                || work.path("cited_by_count").asLong(0) < MIN_CITATIONS) {
            return Optional.empty();
        }
        String rawTitle = ReadingText.oneParagraph(TAG.matcher(work.path("display_name").asText("")).replaceAll(""));
        Optional<String> rawAbstract = rebuildAbstract(work.path("abstract_inverted_index"));
        if (rawTitle.isEmpty() || rawAbstract.isEmpty()) {
            return Optional.empty();
        }
        String summary = ABSTRACT_LABEL.matcher(TAG.matcher(rawAbstract.get()).replaceAll(" ")).replaceFirst("");
        if (TEX.matcher(rawTitle).find() || TEX.matcher(summary).find() || summary.contains("<")) {
            return Optional.empty();
        }
        String title = ReadingText.title(rawTitle);
        String extract = ReadingText.extract(ReadingText.oneParagraph(summary));
        String authors = authors(work.path("authorships"));
        if (title.isEmpty() || extract.isEmpty() || authors == null) {
            // CC BY asks us to credit the authors, so a work without any isn't used
            return Optional.empty();
        }
        return Optional.of(Found.work(id, title, extract, authors, year(work.path("publication_year")), license));
    }

    /** "https://openalex.org/W4250109367" -> "W4250109367", or null if it isn't a work's id. */
    static String workId(String url) {
        if (url == null || !url.startsWith(WORK_PREFIX)) {
            return null;
        }
        String id = url.substring(WORK_PREFIX.length());
        return Source.OPENALEX_ID.matcher(id).matches() ? id : null;
    }

    /**
     * The abstract from OpenAlex's inverted index ({"Photosynthesis": [0], "the": [9, 14]}), its
     * first {@link #MAX_WORDS} words in order. Real indexes sometimes skip positions (words
     * OpenAlex dropped), so the text stops at the first gap, and when anything was left out it
     * ends at the last whole sentence. Empty if the index is malformed: not an object of word ->
     * list of whole numbers, too many words or positions, a word too long, or a position used
     * twice.
     */
    static Optional<String> rebuildAbstract(JsonNode index) {
        if (index == null || !index.isObject() || index.isEmpty() || index.size() > MAX_INDEX_ENTRIES) {
            return Optional.empty();
        }
        String[] words = new String[MAX_WORDS];
        int positions = 0;
        int highest = -1;
        boolean more = false;
        for (Map.Entry<String, JsonNode> entry : index.properties()) {
            String word = entry.getKey();
            JsonNode places = entry.getValue();
            if (word.isEmpty() || word.length() > MAX_WORD_LENGTH || !places.isArray() || places.isEmpty()) {
                return Optional.empty();
            }
            for (JsonNode place : places) {
                if (++positions > MAX_POSITIONS || !place.isIntegralNumber() || !place.canConvertToInt() || place.asInt() < 0) {
                    return Optional.empty();
                }
                int at = place.asInt();
                if (at < MAX_WORDS) {
                    if (words[at] != null) {
                        return Optional.empty();
                    }
                    words[at] = word;
                    highest = Math.max(highest, at);
                } else {
                    more = true;
                }
            }
        }
        List<String> kept = new ArrayList<>();
        for (int i = 0; i <= highest && words[i] != null; i++) {
            kept.add(words[i]);
        }
        if (kept.isEmpty()) {
            return Optional.empty();
        }
        String text = String.join(" ", kept);
        if (more || kept.size() <= highest) {
            int end = Math.max(text.lastIndexOf(". "), Math.max(text.lastIndexOf("! "), text.lastIndexOf("? ")));
            String last = text.substring(text.length() - 1);
            if (!".!?".contains(last)) {
                text = end < 0 ? "" : text.substring(0, end + 1);
            }
        }
        return text.isEmpty() ? Optional.empty() : Optional.of(text);
    }

    /**
     * Up to {@link #MAX_AUTHORS_SHOWN} author names, cleaned, then "and others":
     * "Ada Lovelace, Alan Turing and others". Null when no author has a usable name.
     */
    static String authors(JsonNode authorships) {
        List<String> names = new ArrayList<>();
        int total = 0;
        for (JsonNode authorship : authorships) {
            String name = ReadingText.title(authorship.path("author").path("display_name").asText(""));
            if (name.isEmpty() || name.length() > MAX_AUTHOR) {
                continue;
            }
            total++;
            if (names.size() < MAX_AUTHORS_SHOWN) {
                names.add(name);
            }
        }
        if (names.isEmpty()) {
            return null;
        }
        String joined = String.join(", ", names) + (total > names.size() ? " and others" : "");
        return joined.length() <= MAX_AUTHORS ? joined : null;
    }

    /** The publication year if it's a plausible one, else null (the card just leaves it out). */
    static Integer year(JsonNode year) {
        if (!year.canConvertToInt()) {
            return null;
        }
        int value = year.asInt();
        return value >= 1000 && value <= LocalDate.now(ZoneOffset.UTC).getYear() + 1 ? value : null;
    }

    /** For tests: what's left of today's cap. */
    synchronized int leftToday() {
        LocalDate today = LocalDate.now(clock.withZone(ZoneOffset.UTC));
        return today.equals(day) ? dailyLimit - sentToday : dailyLimit;
    }

}
