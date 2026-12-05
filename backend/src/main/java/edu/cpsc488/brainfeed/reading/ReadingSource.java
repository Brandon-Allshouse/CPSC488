package edu.cpsc488.brainfeed.reading;

import java.io.IOException;
import java.util.Optional;

/**
 * One place Quick reads come from: a client that finds a short, openly licensed read for a topic.
 * ReadingRefresher asks each source in turn, slowly and in the background; nothing a user does
 * makes a source send a request.
 */
public interface ReadingSource {

    /** Which source this is (its allowed host, name, license and link format). */
    Source source();

    /**
     * The read for this topic, or empty if none clearly fits. Text in the result is already
     * cleaned by ReadingText.
     *
     * @throws SourceHttp.RateLimitedException when the site asks us to wait
     * @throws IOException                     when the site can't be reached or answers strangely
     */
    Optional<Found> find(ReadingRepository.DueTopic topic) throws IOException, InterruptedException;

    /** Finds a read for a topic; the lambda form of {@link #find}. */
    interface Finder {
        Optional<Found> find(ReadingRepository.DueTopic topic) throws IOException, InterruptedException;
    }

    /** A source made from a finder, for App's wiring and for tests. */
    static ReadingSource of(Source source, Finder finder) {
        return new ReadingSource() {
            @Override
            public Source source() {
                return source;
            }

            @Override
            public Optional<Found> find(ReadingRepository.DueTopic topic) throws IOException, InterruptedException {
                return finder.find(topic);
            }
        };
    }

    /**
     * What a source found. Wiki pages are known by their numeric page id, arXiv papers by their id
     * (2301.01234); exactly one is set. Either way the link is built from it (Source.link), so no
     * URL from a reply is ever stored.
     */
    record Found(long pageId, String key, String title, String extract) {

        /** A wiki page. */
        public static Found page(long pageId, String title, String extract) {
            return new Found(pageId, null, title, extract);
        }

        /** An arXiv paper. */
        public static Found paper(String key, String title, String extract) {
            return new Found(0, key, title, extract);
        }
    }
}
