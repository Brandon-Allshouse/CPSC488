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
 *   <li>OpenAlex: abstracts of open-access research works in any field. OpenAlex's own data is
 *       CC0, but an abstract belongs to its authors, so only works under CC BY, CC BY-SA, CC0 or
 *       public domain are kept and each row stores its own license (see {@link #licenseFor}).</li>
 * </ul>
 */
public enum Source {
    WIKIPEDIA("wikipedia", "Wikipedia", "en.wikipedia.org", "https://en.wikipedia.org/?curid=", License.CC_BY_SA, 15,
            WikipediaClient.PICKER_VERSION),
    WIKIBOOKS("wikibooks", "Wikibooks", "en.wikibooks.org", "https://en.wikibooks.org/?curid=", License.CC_BY_SA, 8,
            LearningWikiClient.PICKER_VERSION),
    WIKIVERSITY("wikiversity", "Wikiversity", "en.wikiversity.org", "https://en.wikiversity.org/?curid=", License.CC_BY_SA, 8,
            LearningWikiClient.PICKER_VERSION),
    ARXIV("arxiv", "arXiv", "export.arxiv.org", "https://arxiv.org/abs/", License.CC0, 10, 1),
    // Its license is per work (topic_readings.item_license); CC BY is only what most works have.
    OPENALEX("openalex", "OpenAlex", "api.openalex.org", "https://openalex.org/works/", License.CC_BY, 5,
            OpenAlexClient.PICKER_VERSION);

    /** The license a source's text is shared under, shown on every card. */
    public enum License {
        CC_BY_SA("CC BY-SA 4.0", "https://creativecommons.org/licenses/by-sa/4.0/"),
        CC0("CC0 1.0", "https://creativecommons.org/publicdomain/zero/1.0/"),
        // OpenAlex names a work's license without its version ("cc-by"), so these name no version
        // and link the newest one's page.
        CC_BY("CC BY", "https://creativecommons.org/licenses/by/4.0/"),
        CC_BY_SA_ANY("CC BY-SA", "https://creativecommons.org/licenses/by-sa/4.0/"),
        PUBLIC_DOMAIN("Public domain", "https://creativecommons.org/publicdomain/mark/1.0/");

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
    // OpenAlex work ids: W and a number (W4250109367).
    static final Pattern OPENALEX_ID = Pattern.compile("^W\\d{1,12}$");
    // OpenAlex's names for the licenses we keep (best_oa_location.license), as stored in
    // topic_readings.item_license.
    static final Set<String> OPENALEX_LICENSES = Set.of("cc-by", "cc-by-sa", "cc0", "public-domain");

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
     * How many topics ReadingRefresher looks up for this source each run. The three wikis share
     * one pace and each lookup may add a request for its picture (see ReadingRefresher), so they
     * take few enough to keep a run near the 10 minutes between runs. OpenAlex takes few because
     * of its daily budget (OpenAlexClient).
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
        return this == WIKIPEDIA || this == WIKIBOOKS || this == WIKIVERSITY;
    }

    /** arXiv and OpenAlex link by an id of their own (item_key); the wikis by page id. */
    public boolean keyed() {
        return this == ARXIV || this == OPENALEX;
    }

    /**
     * The license a stored row is shown under. Every source but OpenAlex has one license for all
     * its text; an OpenAlex row has its work's own ({@code itemLicense}, one of
     * {@link #OPENALEX_LICENSES}). Empty when an OpenAlex row has no license we know, so it isn't
     * shown at all rather than under the wrong one.
     */
    public Optional<License> licenseFor(String itemLicense) {
        if (this != OPENALEX) {
            return Optional.of(license);
        }
        if (itemLicense == null) {
            return Optional.empty();
        }
        return switch (itemLicense) {
            case "cc-by" -> Optional.of(License.CC_BY);
            case "cc-by-sa" -> Optional.of(License.CC_BY_SA_ANY);
            case "cc0" -> Optional.of(License.CC0);
            case "public-domain" -> Optional.of(License.PUBLIC_DOMAIN);
            default -> Optional.empty();
        };
    }

    /**
     * The link to the full text: the wiki page by its numeric id, or the arXiv abstract page or
     * OpenAlex work page by its checked id. Null when the id isn't one this source uses, so a bad
     * row shows no link rather than a wrong one.
     */
    public String link(Long pageId, String key) {
        if (this == ARXIV) {
            return key != null && ARXIV_ID.matcher(key).matches() ? linkPrefix + key : null;
        }
        if (this == OPENALEX) {
            return key != null && OPENALEX_ID.matcher(key).matches() ? linkPrefix + key : null;
        }
        return pageId != null && pageId > 0 ? linkPrefix + pageId : null;
    }

    /** The source with this {@link #id}, or empty for anything else. */
    public static Optional<Source> fromId(String id) {
        return Arrays.stream(values()).filter(source -> source.id.equals(id)).findFirst();
    }
}
