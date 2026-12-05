package edu.cpsc488.brainfeed.reading;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/** Builds the Quick read sources App hands to ReadingRefresher, from the READING_SOURCES setting. */
public final class ReadingSources {

    private static final Logger log = LoggerFactory.getLogger(ReadingSources.class);

    /** Static helpers only. */
    private ReadingSources() {
    }

    /**
     * The sources to use, in {@link Source} order. The three wikis share one transport paced
     * {@link WikipediaClient#MIN_GAP} apart, since Wikimedia counts them together; arXiv gets its
     * own, paced {@link ArxivClient#MIN_GAP} apart.
     *
     * @param enabled comma-separated source ids ("wikipedia,arxiv"), or blank for all. Names that
     *                aren't sources are logged and ignored; they can never add a host.
     * @param contact WIKIPEDIA_CONTACT, for the User-Agent (see SourceHttp.userAgent)
     */
    public static List<ReadingSource> build(String enabled, String contact) {
        Set<Source> wanted = enabledSources(enabled);
        String userAgent = SourceHttp.userAgent(contact);
        SourceHttp.Transport wikimedia = SourceHttp.paced(SourceHttp.httpTransport(userAgent), WikipediaClient.MIN_GAP);
        SourceHttp.Transport arxiv = SourceHttp.paced(SourceHttp.httpTransport(userAgent), ArxivClient.MIN_GAP);
        List<ReadingSource> sources = new ArrayList<>();
        for (Source source : wanted) {
            sources.add(switch (source) {
                case WIKIPEDIA -> new WikipediaClient(wikimedia);
                case WIKIBOOKS, WIKIVERSITY -> new LearningWikiClient(source, wikimedia);
                case ARXIV -> new ArxivClient(arxiv);
            });
        }
        return sources;
    }

    /** The sources named in the setting; every source when it's blank. */
    static Set<Source> enabledSources(String enabled) {
        if (enabled == null || enabled.isBlank()) {
            return EnumSet.allOf(Source.class);
        }
        Set<Source> wanted = EnumSet.noneOf(Source.class);
        for (String name : enabled.split(",")) {
            Optional<Source> source = Source.fromId(name.strip().toLowerCase(Locale.ROOT));
            if (source.isPresent()) {
                wanted.add(source.get());
            } else if (!name.isBlank()) {
                // not quoted back: it's only a setting, but it's still free text
                log.warn("READING_SOURCES has a name that isn't a Quick read source; it was ignored");
            }
        }
        return wanted;
    }
}
