package edu.cpsc488.brainfeed.reading;

import java.util.Arrays;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Where Quick reads come from. This is the allow-list: the backend only ever sends requests to the
 * {@link #apiHost} of one of these (SourceHttp refuses any other host), and every link shown to
 * people is built here from the fixed site and an id we checked, never copied from a reply.
 * Adding a source means adding it here and to topic_readings_source_valid in R__schema.sql.
 *
 * <p>Each is an official, keyless API whose text is openly licensed (see "Quick reads" in
 * docs/architecture.md for why these were picked):
 * <ul>
 *   <li>Wikipedia: encyclopedia article openings, CC BY-SA 4.0.</li>
 *   <li>Wikibooks: open textbooks, CC BY-SA 4.0.</li>
 *   <li>Wikiversity: open course and lesson pages, CC BY-SA 4.0.</li>
 *   <li>arXiv: abstracts of introductions, tutorials and lecture notes for science, math and
 *       computing topics. arXiv's metadata (abstracts included) is CC0.</li>
 * </ul>
 */
public enum Source {
    WIKIPEDIA("wikipedia", "Wikipedia", "en.wikipedia.org", "https://en.wikipedia.org/?curid=", License.CC_BY_SA, 20, 1),
    WIKIBOOKS("wikibooks", "Wikibooks", "en.wikibooks.org", "https://en.wikibooks.org/?curid=", License.CC_BY_SA, 10,
            LearningWikiClient.PICKER_VERSION),
    WIKIVERSITY("wikiversity", "Wikiversity", "en.wikiversity.org", "https://en.wikiversity.org/?curid=", License.CC_BY_SA, 10,
            LearningWikiClient.PICKER_VERSION),
    ARXIV("arxiv", "arXiv", "export.arxiv.org", "https://arxiv.org/abs/", License.CC0, 10, 1);

    /** The license a source's text is shared under, shown on every card. */
    public enum License {
        CC_BY_SA("CC BY-SA 4.0", "https://creativecommons.org/licenses/by-sa/4.0/"),
        CC0("CC0 1.0", "https://creativecommons.org/publicdomain/zero/1.0/");

        private final String label;
        private final String url;

        License(String label, String url) {
            this.label = label;
            this.url = url;
        }

        /** "CC BY-SA 4.0". */
        public String label() {
            return label;
        }

        /** The license's page on creativecommons.org. */
        public String url() {
            return url;
        }
    }

    // New-style ids (2301.01234) and old-style ones (hep-th/9812234 or math.GT/0309136), without a
    // version. Only these characters can end up in a link.
    static final Pattern ARXIV_ID = Pattern.compile("^(\\d{4}\\.\\d{4,5}|[a-z-]{2,20}(\\.[A-Z]{2})?/\\d{7})$");

    /** Every host the backend may contact for Quick reads (SourceHttp checks each request). */
    static final Set<String> API_HOSTS = Arrays.stream(values()).map(Source::apiHost).collect(Collectors.toUnmodifiableSet());

    private final String id;
    private final String displayName;
    private final String apiHost;
    private final String linkPrefix;
    private final License license;
    private final int topicsPerRun;
    private final int pickerVersion;

    Source(String id, String displayName, String apiHost, String linkPrefix, License license, int topicsPerRun,
           int pickerVersion) {
        this.id = id;
        this.displayName = displayName;
        this.apiHost = apiHost;
        this.linkPrefix = linkPrefix;
        this.license = license;
        this.topicsPerRun = topicsPerRun;
        this.pickerVersion = pickerVersion;
    }

    /** As stored in topic_readings.source and sent in JSON ("wikibooks"). */
    public String id() {
        return id;
    }

    /** As shown to people ("Wikibooks"). */
    public String displayName() {
        return displayName;
    }

    /** The only host requests for this source go to. */
    public String apiHost() {
        return apiHost;
    }

    public License license() {
        return license;
    }

    /**
     * How many topics ReadingRefresher looks up for this source each run. Wikipedia keeps its 20;
     * the others share Wikipedia's pace (see ReadingRefresher), so they take fewer to keep a run
     * inside the 10 minutes between runs.
     */
    int topicsPerRun() {
        return topicsPerRun;
    }

    /**
     * Which version of this source's rules for picking a page saved a row (stored in
     * topic_readings.picker_version). Raising it makes ReadingRefresher look every topic up again
     * from this source at once, so rows the old rules chose don't wait for their 30-day refresh.
     */
    int pickerVersion() {
        return pickerVersion;
    }

    /**
     * The three wikis are all Wikimedia's servers and share one rate limit, so they share one
     * request pace and a "slow down" from one pauses all three.
     */
    boolean wikimedia() {
        return this != ARXIV;
    }

    /**
     * The link to the full text: the wiki page by its numeric id, or the arXiv abstract page by
     * its checked id. Null when the id isn't one this source uses, so a bad row shows no link
     * rather than a wrong one.
     */
    public String link(Long pageId, String key) {
        if (this == ARXIV) {
            return key != null && ARXIV_ID.matcher(key).matches() ? linkPrefix + key : null;
        }
        return pageId != null && pageId > 0 ? linkPrefix + pageId : null;
    }

    /** The source with this {@link #id}, or empty for anything else. */
    public static Optional<Source> fromId(String id) {
        return Arrays.stream(values()).filter(source -> source.id.equals(id)).findFirst();
    }
}
