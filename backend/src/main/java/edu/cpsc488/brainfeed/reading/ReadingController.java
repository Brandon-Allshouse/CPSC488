package edu.cpsc488.brainfeed.reading;

import edu.cpsc488.brainfeed.ApiException;
import edu.cpsc488.brainfeed.RequestLimit;
import edu.cpsc488.brainfeed.feed.FeedController;
import io.javalin.config.RoutesConfig;
import io.javalin.http.Context;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * GET /api/readings: the Quick reads (Wikipedia openings) for the topics someone is watching.
 * Public like the feed, so guests get them too. It only reads what ReadingRefresher already
 * stored and never contacts Wikipedia, so it's one indexed query however it's called.
 */
public class ReadingController {

    // The feed shows one after every few videos, so 30 covers 150+ videos of scrolling.
    static final int MAX_READINGS = 30;

    /** JSON body of GET /api/readings. */
    record ReadingsResponse(List<ReadingRepository.Reading> readings) {
    }

    /** The parsed ?topics= ids and ?seed= (0 when left out). */
    record ReadingsQuery(Set<Integer> topicIds, long seed) {
    }

    private final ReadingRepository readings;
    // The feed asks once per visit, so this is the same generous per-IP number as its other reads
    // (see FeedController); it only stops a flood. Counted before the query is even parsed.
    private final RequestLimit limit = RequestLimit.perIp("readings_rate_limited",
            FeedController.READS_PER_IP_PER_MINUTE, FeedController.SLOW_DOWN);

    /** Wired up in App. */
    public ReadingController(ReadingRepository readings) {
        this.readings = readings;
    }

    /** Adds GET /api/readings. */
    public void register(RoutesConfig routes) {
        routes.get("/api/readings", this::handleReadings);
    }

    /** GET /api/readings: up to 30 stored Quick reads for the topics, shuffled by the seed. */
    private void handleReadings(Context ctx) {
        limit.checkIp(ctx);
        ReadingsQuery query = parseQuery(ctx.queryParam("topics"), ctx.queryParam("seed"));
        ctx.json(new ReadingsResponse(readings.forTopics(query.topicIds(), query.seed(), MAX_READINGS)));
    }

    /**
     * Same rules as the feed's query: 1 to {@link FeedController#MAX_TOPICS_PER_REQUEST} topic ids
     * and an optional numeric seed, otherwise a 400. Ids that aren't topics just match nothing.
     */
    static ReadingsQuery parseQuery(String topicsParam, String seedParam) {
        if (topicsParam == null || topicsParam.isBlank()) {
            throw ApiException.badRequest("Pick at least one topic.");
        }
        // split stops one past the limit, so a huge list isn't split all the way just to be refused
        String[] parts = topicsParam.split(",", FeedController.MAX_TOPICS_PER_REQUEST + 2);
        if (parts.length > FeedController.MAX_TOPICS_PER_REQUEST) {
            throw ApiException.badRequest("Too many topics.");
        }
        try {
            Set<Integer> ids = new LinkedHashSet<>();
            for (String part : parts) {
                ids.add(Integer.parseInt(part.strip()));
            }
            long seed = seedParam == null || seedParam.isBlank() ? 0 : Long.parseLong(seedParam.strip());
            return new ReadingsQuery(ids, seed);
        } catch (NumberFormatException e) {
            throw ApiException.badRequest("Invalid request.");
        }
    }
}
