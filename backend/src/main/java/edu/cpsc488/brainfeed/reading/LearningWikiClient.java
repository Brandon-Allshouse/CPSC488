package edu.cpsc488.brainfeed.reading;

import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * Finds a textbook page (Wikibooks) or a course page (Wikiversity) for a topic, through the same
 * official MediaWiki API as Wikipedia (see {@link MediaWikiApi}), on the wiki's fixed host. Both
 * are Wikimedia projects whose text is CC BY-SA 4.0, like Wikipedia's.
 *
 * <p>These wikis are organized as books and courses, and their search happily ranks pages where
 * the topic is a side word: for Math it offered "C programming/Further math", for Chemistry
 * "Mathematics for Chemistry", for Programming "Ada Programming". So a page is only used when it's
 * about the topic as a whole, and no card beats a wrong card. One search per topic (a sub-topic
 * with its subject; a subject by its full name, "Mathematics" for Math, taken from its Wikipedia
 * article), then, best first:
 * <ol>
 *   <li>a book or course page about the topic in general: its title is the topic's name with at
 *       most general words around it ("General Chemistry", "Principles of Economics",
 *       "Introduction to Philosophy", "World History"), and for a sub-topic its subject's words
 *       ("Python Programming" for Python under Programming)</li>
 *   <li>the opening chapter of such a book ("Principles of Economics/What Is Economics")</li>
 *   <li>for a sub-topic, a chapter titled like it in a general book on its subject
 *       ("General Biology/Genetics", "Introduction to Philosophy/What is Ethics")</li>
 * </ol>
 * A title with any other word is refused: "Canadian History" for History, "Organic Chemistry" for
 * Chemistry, "Ada Programming" for Programming. So are exercise, solution and exam pages, and
 * pages about the wiki. Many book front pages are only a table of contents or notes for editors,
 * so only whole-sentence prose about the subject is kept ({@link ReadingText#prose}), and a page
 * with less than {@link #MIN_PROSE} characters of it isn't used.
 *
 * <p>Security: the same as WikipediaClient. The host comes from {@link Source}, the topic name is
 * only ever a URL-encoded search value, and replies are capped and cleaned as untrusted text.
 */
public class LearningWikiClient implements ReadingSource {

    /**
     * The version of the rules above (Source.pickerVersion). Raise it whenever they change, so
     * rows the old rules picked are looked up again at once. 1 was the first, looser picker; 3
     * added the page's lead picture (see CommonsImages).
     */
    static final int PICKER_VERSION = 3;
    // Book and course pages often have empty or contents-only openings, so look at a few more
    // results than Wikipedia's 5. Still one request.
    static final int SEARCH_RESULTS = 8;
    // Twice Wikipedia's minimum: a book's opening that's left with one sentence after the notes
    // for editors are taken out ("Standard topics are covered.") isn't worth a card.
    static final int MIN_PROSE = 160;
    // Words that don't say what a topic is about, so they needn't appear in the page.
    private static final Set<String> FILLER = Set.of("and", "the", "of", "to", "in", "for", "a", "an", "on", "with");
    // Words a general book on a topic may add to its name, as match keys (plurals dropped):
    // "General Chemistry", "Basics of Physics", "World History", "Introduction to Economics".
    private static final Set<String> GENERAL = Set.of("general", "introduction", "introductory", "intro", "basic",
            "fundamental", "principle", "elementary", "beginner", "beginning", "foundation", "essential", "world",
            "overview", "understanding", "learning", "learn", "what", "is", "are", "about");
    // Pages that test or drill rather than teach.
    private static final Set<String> DRILLS = Set.of("exercise", "solution", "problem", "answer", "quiz", "test",
            "worksheet", "exam", "revision", "homework");
    // Pages about using the wiki, which a search for "Accounting" can still find.
    private static final List<String> META_PREFIXES = List.of("using wikibooks", "wikibooks", "wikiversity",
            "help", "main page", "shelf:", "subject:", "category:", "portal:", "school:", "topic:");
    // Chapters every book has that are about the book, not the subject.
    private static final Set<String> META_CHAPTERS = Set.of("about", "about this book", "contributing",
            "contributors", "acknowledgements", "acknowledgments", "authors", "credits", "contents",
            "table of contents", "resources", "external resources", "external links", "license", "print version",
            "cover", "book cover", "index", "glossary", "references", "bibliography", "preface");

    private final Source source;
    private final SourceHttp.Transport transport;

    /**
     * @param source    {@link Source#WIKIBOOKS} or {@link Source#WIKIVERSITY}
     * @param transport the shared Wikimedia transport from App (paced like Wikipedia), or a fake in tests
     */
    LearningWikiClient(Source source, SourceHttp.Transport transport) {
        if (source != Source.WIKIBOOKS && source != Source.WIKIVERSITY) {
            throw new IllegalArgumentException("Not a learning wiki: " + source);
        }
        this.source = source;
        this.transport = transport;
    }

    @Override
    public Source source() {
        return source;
    }

    /** One search for the topic, then {@link #pick}. Empty for a blank name, with no request. */
    @Override
    public Optional<Found> find(ReadingRepository.DueTopic topic) throws IOException, InterruptedException {
        if (topic.name() == null || topic.name().isBlank()) {
            return Optional.empty();
        }
        JsonNode body = MediaWikiApi.get(transport, searchUri(searchQuery(topic)), source.displayName());
        return CommonsImages.addImage(transport, source, body, pick(body, topic));
    }

    /**
     * What to search for: a sub-topic with its subject ("Grammar English", so English grammar
     * comes before French), a subject by its full name (the article title set by hand or the one
     * Wikipedia found: "Outer space", "Mathematics"), otherwise its name.
     */
    static String searchQuery(ReadingRepository.DueTopic topic) {
        if (topic.subjectName() != null && !topic.subjectName().isBlank()) {
            return topic.name() + " " + topic.subjectName();
        }
        for (String title : new String[]{topic.wikipediaTitle(), topic.foundTitle()}) {
            if (title != null && !title.isBlank()) {
                return title;
            }
        }
        return topic.name();
    }

    /** A full-text search of the wiki's main namespace with each result's opening as plain text. */
    URI searchUri(String query) {
        Map<String, String> params = MediaWikiApi.baseParams(SEARCH_RESULTS);
        params.put("generator", "search");
        params.put("gsrsearch", query);
        params.put("gsrlimit", String.valueOf(SEARCH_RESULTS));
        // book and course pages only, not talk pages, user pages or the wiki's own help pages
        params.put("gsrnamespace", "0");
        return MediaWikiApi.uri(MediaWikiApi.apiUrl(source), params);
    }

    /** The best usable result for the topic (see the class comment), or empty when none is clearly about it. */
    static Optional<Found> pick(JsonNode body, ReadingRepository.DueTopic topic) {
        List<Set<String>> names = names(topic.name(), topic.wikipediaTitle(), topic.foundTitle());
        if (names.isEmpty()) {
            return Optional.empty();
        }
        boolean subTopic = topic.subjectName() != null && !topic.subjectName().isBlank();
        List<Set<String>> subjectNames = subTopic ? names(topic.subjectName(), topic.subjectTitle()) : List.of();
        // a sub-topic's book may also carry its subject's words ("Python Programming")
        Set<String> extra = new LinkedHashSet<>(GENERAL);
        subjectNames.forEach(extra::addAll);

        List<Predicate<List<String>>> steps = new ArrayList<>();
        steps.add(parts -> parts.size() == 1 && aboutAsAWhole(parts.getFirst(), names, extra));
        steps.add(parts -> parts.size() == 2 && aboutAsAWhole(parts.getFirst(), names, extra)
                && openingChapter(parts.getLast(), names));
        if (subTopic) {
            steps.add(parts -> parts.size() == 2 && aboutAsAWhole(parts.getFirst(), subjectNames, GENERAL)
                    && aboutAsAWhole(parts.getLast(), names, GENERAL));
        }
        List<JsonNode> pages = MediaWikiApi.pages(body);
        for (Predicate<List<String>> step : steps) {
            for (JsonNode page : pages) {
                List<String> parts = parts(page);
                if (!isDrill(parts) && step.test(parts)) {
                    Optional<Found> found = usable(page);
                    if (found.isPresent()) {
                        return found;
                    }
                }
            }
        }
        return Optional.empty();
    }

    /** {@link #pick(JsonNode, ReadingRepository.DueTopic)} for a topic known only by name. */
    static Optional<Found> pick(JsonNode body, String topicName, String subjectName) {
        return pick(body, new ReadingRepository.DueTopic(0, topicName, subjectName, null));
    }

    /**
     * True if the title has every word of one of the names and nothing else but {@code allowed}
     * words: "General Chemistry" is about Chemistry as a whole, "Mathematics for Chemistry" and
     * "Organic Chemistry" aren't.
     */
    static boolean aboutAsAWhole(String title, List<Set<String>> names, Set<String> allowed) {
        Set<String> words = new LinkedHashSet<>(words(title));
        for (Set<String> name : names) {
            if (words.containsAll(name)) {
                Set<String> rest = new LinkedHashSet<>(words);
                rest.removeAll(name);
                if (allowed.containsAll(rest)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** "Introduction", "Overview", "What Is Economics": a chapter that opens the book. */
    static boolean openingChapter(String chapter, List<Set<String>> names) {
        Set<String> allowed = new LinkedHashSet<>(GENERAL);
        names.forEach(allowed::addAll);
        List<String> words = words(chapter);
        return !words.isEmpty() && allowed.containsAll(words)
                && (words.contains("introduction") || words.contains("overview") || words.contains("what"));
    }

    // Exercise, solution and exam pages drill rather than teach.
    private static boolean isDrill(List<String> parts) {
        return parts.stream().flatMap(part -> words(part).stream()).anyMatch(DRILLS::contains);
    }

    /** Each name's words, without empty or repeated names. */
    static List<Set<String>> names(String... names) {
        List<Set<String>> out = new ArrayList<>();
        for (String name : names) {
            if (name == null || name.isBlank()) {
                continue;
            }
            Set<String> words = new LinkedHashSet<>(words(name));
            if (!words.isEmpty() && !out.contains(words)) {
                out.add(words);
            }
        }
        return out;
    }

    // "Calculus/Integration techniques" -> [Calculus, Integration techniques]; never empty
    private static List<String> parts(JsonNode page) {
        return Arrays.asList(page.path("title").asText("").split("/", -1));
    }

    /**
     * True if every word appears in the text as a whole word, ignoring case and plurals. Part of
     * a word doesn't count: "art" isn't found in "start".
     */
    static boolean containsAll(String text, List<String> words) {
        Set<String> keys = Arrays.stream(WikipediaClient.matchKey(text).split(" "))
                .map(WikipediaClient::matchKey)
                .collect(Collectors.toSet());
        return keys.containsAll(words);
    }

    /** The words of a name that say what it's about, each as a match key ("Waves and Sound" -> wave, sound). */
    static List<String> words(String name) {
        return Arrays.stream(WikipediaClient.matchKey(name).split(" "))
                .filter(word -> !word.isBlank() && !FILLER.contains(word))
                .map(WikipediaClient::matchKey)
                .distinct()
                .toList();
    }

    /**
     * The page as a Found, or empty if it's not a content page, it's about the wiki or the book
     * rather than the subject, or it has too little prose.
     */
    private static Optional<Found> usable(JsonNode page) {
        if (!MediaWikiApi.isContentPage(page)) {
            return Optional.empty();
        }
        String rawTitle = page.path("title").asText("");
        String lower = rawTitle.toLowerCase(Locale.ROOT);
        String chapter = parts(page).getLast().strip().toLowerCase(Locale.ROOT);
        if (META_PREFIXES.stream().anyMatch(lower::startsWith) || META_CHAPTERS.contains(chapter)) {
            return Optional.empty();
        }
        String title = ReadingText.pageTitle(rawTitle);
        String extract = ReadingText.extract(ReadingText.prose(page.path("extract").asText("")));
        if (title.isEmpty() || extract.length() < MIN_PROSE) {
            return Optional.empty();
        }
        return Optional.of(Found.page(page.path("pageid").asLong(), title, extract));
    }
}
