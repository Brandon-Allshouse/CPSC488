package edu.cpsc488.brainfeed.feed;

import com.fasterxml.jackson.databind.JsonNode;
import edu.cpsc488.brainfeed.ApiException;
import edu.cpsc488.brainfeed.RequestBodies;
import edu.cpsc488.brainfeed.RequestLimit;
import edu.cpsc488.brainfeed.auth.AuthController;
import edu.cpsc488.brainfeed.auth.User;
import io.javalin.config.RoutesConfig;
import io.javalin.http.Context;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Endpoints for topics, interests and the video feed. The request and response shapes are in
 * docs/api.md ("Feed API").
 *
 * <p>/api/topics and /api/feed are public so guests can use them. Videos are served from our
 * database. The only way the feed reaches YouTube is asking FeedRefresher to fetch topics that have
 * never been searched, and that has a daily budget, so nobody can burn through our quota.
 *
 * <p>The feed leaves out videos the viewer disliked and shows less from channels they disliked:
 * a signed-in user's thumbs come from the database, a guest's are sent along by their browser.
 *
 * <p>/api/me/interests and /api/me/video-feedback need a login and only touch the logged-in user's
 * own rows. The user comes from the session cookie, so there's no user id in the request to tamper
 * with.
 */
public class FeedController {

    private static final Logger log = LoggerFactory.getLogger(FeedController.class);

    static final int PAGE_SIZE = 10;
    // way more than anyone will scroll, and stops requests for page 1,000,000
    static final int MAX_PAGE = 100;
    // Nobody picks 200 topics: "Select all subjects" sends the subjects only (at most 40, see
    // TopicFinder.LIMITS), so anything past this is junk.
    public static final int MAX_TOPICS_PER_REQUEST = 200;
    // A guest's browser keeps their 50 newest likes and dislikes (see guestVotes.ts), so more than
    // that is a tampered request. It also keeps the URL well under any server's length limit.
    static final int MAX_GUEST_VOTES = 50;

    // Per-minute request limits (see RequestLimit), worked out from what FeedPage sends. A fast
    // scroller swipes about one video a second: 6 feed pages a minute, plus at most 20 "still
    // finding videos" re-checks. A thumbs vote makes the feed re-read the pages already loaded when
    // the user next reaches the bottom, which deep into a long session is a few dozen at once; the
    // very worst case (100 pages loaded, a vote on every page) is about 600 a minute. Per IP the
    // limits are high because a campus or a household can share one address; they still turn a
    // flood into at most 20 feed queries a second. Topics, interests and the feedback lists load
    // once per page view. Per account, 120 votes or interest saves a minute is two a second, faster
    // than anyone taps.
    static final int FEED_PER_IP_PER_MINUTE = 1_200;
    public static final int READS_PER_IP_PER_MINUTE = 600;
    public static final int WRITES_PER_IP_PER_MINUTE = 600;
    public static final int WRITES_PER_USER_PER_MINUTE = 120;
    public static final String SLOW_DOWN = "Too many requests. Wait a minute and try again.";
    public static final String SLOW_DOWN_CHANGES = "You're making changes very fast. Wait a minute and try again.";
    public static final String INVALID_VIDEO_ID = "Invalid video id.";
    public static final String VIDEO_NOT_FOUND = "Video not found.";
    static final String LIKED = "liked";
    static final String DISLIKED = "disliked";

    /**
     * JSON body of PUT /api/me/interests. Unknown fields are refused (see App). topicIds is read as
     * a JSON node so "7" and 1.5 are refused instead of turned into numbers (see NumberInput).
     */
    record InterestsRequest(JsonNode topicIds) {
    }

    /** JSON body of PUT /api/me/video-feedback/{youtubeId}: "liked" or "disliked". */
    record FeedbackRequest(String feedback) {
    }

    /**
     * nextPage is null when there are no more videos. fetching is true while videos for some of the
     * picked topics are still being found on YouTube, so the frontend should check again soon.
     * asOf is the moment a signed-in viewer's mastery boosts are worked out at (epoch milliseconds,
     * null for guests): the frontend sends it back with the next pages so they don't shift.
     */
    record FeedPage(List<Video> videos, Integer nextPage, boolean fetching, Long asOf) {
    }

    /**
     * Which topics a signed-in viewer's feed brings forward a little, from their topic mastery as
     * it was at {@code asOf} (MasteryRepository.feedBoosts). An interface so the feed package
     * doesn't depend on mastery, which already uses it.
     */
    public interface MasteryBoosts {
        /** The viewer's boosted topics, at most one entry per topic. */
        List<FeedBoost> boosts(long userId, Instant asOf);
    }

    // asOf can't be older than this. A tab left open longer just gets a fresh one, which may move
    // the pages after it once; anything older (or in the future) is ignored the same way, so a
    // tampered value can only pick a moment in the viewer's own last day.
    static final Duration MAX_AS_OF_AGE = Duration.ofDays(1);

    /** Starts finding videos for topics that have none yet (see FeedRefresher). */
    public interface MissingVideoFetcher {
        /** Returns true if videos for some of these topics are being fetched right now. */
        boolean fetchMissing(Collection<Integer> topicIds);
    }

    /** The parsed query string of GET /api/feed. */
    record FeedQuery(List<Integer> topicIds, long seed, int page, VideoLength length) {
    }

    private final TopicRepository topics;
    private final VideoRepository videos;
    private final AuthController auth;
    /**
     * Starts writing summaries and quizzes for videos about to be shown (see
     * StudyGenerator.prefetch), so they're ready by the time someone scrolls to them. It enforces
     * its own limits; the feed just says what it served and to whom.
     */
    public interface StudyPrefetcher {
        /** Lines up summaries for these videos, in the order shown. {@code ip} counts toward a per-IP cap. */
        void prefetch(List<String> youtubeIds, String ip);
    }

    private final MissingVideoFetcher fetcher;
    private final StudyPrefetcher prefetcher;
    private final MasteryBoosts boosts;
    private final Clock clock;
    private final RequestLimit feedLimit = RequestLimit.perIp("feed_rate_limited", FEED_PER_IP_PER_MINUTE, SLOW_DOWN);
    private final RequestLimit readLimit = RequestLimit.perIp("feed_reads_rate_limited", READS_PER_IP_PER_MINUTE, SLOW_DOWN);
    private final RequestLimit writeLimit = RequestLimit.perIpAndUser("feed_writes_rate_limited",
            WRITES_PER_IP_PER_MINUTE, WRITES_PER_USER_PER_MINUTE, SLOW_DOWN_CHANGES);

    /** Without summaries ahead of time, e.g. in tests that don't care about them. */
    public FeedController(TopicRepository topics, VideoRepository videos, AuthController auth,
                          MissingVideoFetcher fetcher) {
        this(topics, videos, auth, fetcher, (ids, ip) -> { });
    }

    /** Without mastery boosts: every viewer gets the plain (thumbs-weighted) shuffle. */
    public FeedController(TopicRepository topics, VideoRepository videos, AuthController auth,
                          MissingVideoFetcher fetcher, StudyPrefetcher prefetcher) {
        this(topics, videos, auth, fetcher, prefetcher, (userId, asOf) -> List.of(), Clock.systemUTC());
    }

    /** Wired up in App: {@code fetcher} is the FeedRefresher (or a no-op without a YouTube key). */
    public FeedController(TopicRepository topics, VideoRepository videos, AuthController auth,
                          MissingVideoFetcher fetcher, StudyPrefetcher prefetcher, MasteryBoosts boosts) {
        this(topics, videos, auth, fetcher, prefetcher, boosts, Clock.systemUTC());
    }

    /** Lets tests set the clock that asOf is checked against. */
    FeedController(TopicRepository topics, VideoRepository videos, AuthController auth, MissingVideoFetcher fetcher,
                   StudyPrefetcher prefetcher, MasteryBoosts boosts, Clock clock) {
        this.topics = topics;
        this.videos = videos;
        this.auth = auth;
        this.fetcher = fetcher;
        this.prefetcher = prefetcher;
        this.boosts = boosts;
        this.clock = clock;
    }

    /** Adds the topic, interest, feedback and feed routes. */
    public void register(RoutesConfig routes) {
        routes.get("/api/topics", this::handleTopics);
        routes.get("/api/me/interests", this::handleGetInterests);
        routes.put("/api/me/interests", this::handlePutInterests);
        routes.get("/api/me/video-feedback", this::handleGetFeedback);
        routes.put("/api/me/video-feedback/{youtubeId}", this::handlePutFeedback);
        routes.delete("/api/me/video-feedback/{youtubeId}", this::handleDeleteFeedback);
        routes.get("/api/feed", this::handleFeed);
    }

    // Every handler counts the request first, before the session lookup or any input check, so a
    // flood of junk is limited too.
    // A signed-in viewer also gets the typed topics they follow that are still waiting for the AI
    // review; nobody else sees those yet (SECURITY.md gap 17).
    private void handleTopics(Context ctx) {
        readLimit.checkIp(ctx);
        ctx.json(Map.of("topics", topics.listAll(viewerId(ctx))));
    }

    /** GET /api/me/interests: the topic ids the user picked, empty if none yet. */
    private void handleGetInterests(Context ctx) {
        readLimit.checkIp(ctx);
        User user = requireUser(ctx);
        ctx.json(Map.of("topicIds", topics.findInterests(user.id())));
    }

    /** PUT /api/me/interests: replaces the user's picked topics (all must exist) and echoes them back. */
    private void handlePutInterests(Context ctx) {
        User user = requireWriter(ctx);
        List<Integer> ids = NumberInput.topicIds(RequestBodies.parse(ctx, InterestsRequest.class).topicIds());
        Set<Integer> picked = checkTopicIds(ids, knownTopicIds(ids, user.id()));
        topics.replaceInterests(user.id(), picked);
        ctx.json(Map.of("topicIds", List.copyOf(picked)));
    }

    /** GET /api/me/video-feedback: the user's liked and disliked videos, A to Z by title. */
    private void handleGetFeedback(Context ctx) {
        readLimit.checkIp(ctx);
        User user = requireUser(ctx);
        ctx.json(Map.of(
                "likedVideos", videos.findFeedback(user.id(), LIKED),
                "dislikedVideos", videos.findFeedback(user.id(), DISLIKED)));
    }

    /**
     * PUT /api/me/video-feedback/{youtubeId}: saves a like or dislike. 400 if the video isn't in our
     * database, 409 for a new vote past VideoRepository.MAX_VOTES.
     */
    private void handlePutFeedback(Context ctx) {
        User user = requireWriter(ctx);
        String youtubeId = checkYoutubeId(ctx.pathParam("youtubeId"));
        FeedbackRequest request = RequestBodies.parse(ctx, FeedbackRequest.class);
        String feedback = checkFeedback(request.feedback());
        if (!videos.saveFeedback(user.id(), youtubeId, feedback)) {
            throw ApiException.badRequest(VIDEO_NOT_FOUND);
        }
        ctx.status(204);
    }

    /** DELETE /api/me/video-feedback/{youtubeId}: clears the user's vote; clearing none is fine too. */
    private void handleDeleteFeedback(Context ctx) {
        User user = requireWriter(ctx);
        String youtubeId = checkYoutubeId(ctx.pathParam("youtubeId"));
        videos.clearFeedback(user.id(), youtubeId);
        ctx.status(204);
    }

    /**
     * GET /api/feed?topics=1,2,3&seed=123&page=0, plus &length=any|short|long, &asOf=millis from
     * signed-in viewers after the first page and &disliked=id,id&liked=id,id from guests. Videos the
     * viewer disliked are left out and their channels come up less; a signed-in viewer also gets
     * videos they've already seen last and a few videos brought forward from topics where their
     * mastery could use them (see VideoRepository.page). Each page is then reordered for variety
     * (FeedVariety).
     */
    private void handleFeed(Context ctx) {
        feedLimit.checkIp(ctx);
        FeedQuery query = parseFeedQuery(ctx.queryParam("topics"), ctx.queryParam("seed"), ctx.queryParam("page"),
                ctx.queryParam("length"));
        Long viewerId = viewerId(ctx);
        Set<Integer> topicIds = checkTopicIds(query.topicIds(), knownTopicIds(query.topicIds(), viewerId));
        FeedVotes votes = feedVotes(viewerId, ctx.queryParam("disliked"), ctx.queryParam("liked"));

        // One extra video at the end says whether there's another page, and after page 0 one extra
        // at the start is the video the previous page ended with, so the variety reorder can avoid
        // its channel too.
        int offset = query.page() * PAGE_SIZE;
        int from = Math.max(0, offset - 1);
        int limit = PAGE_SIZE + 1 + (offset - from);
        List<Video> found;
        Instant asOf = null;
        if (viewerId == null) {
            found = videos.page(topicIds, votes, query.length(), null, query.seed(), from, limit);
        } else {
            asOf = asOf(ctx.queryParam("asOf"), clock.instant());
            found = videos.page(topicIds, votes, masteryBoosts(viewerId, asOf), asOf, query.length(), query.seed(),
                    from, limit);
        }
        // only on the first page: that is where a new pick shows up, and scrolling shouldn't re-check
        boolean fetching = query.page() == 0 && fetcher.fetchMissing(topicIds);
        FeedPage page = toPage(withVariety(found, offset > from), query.page(), fetching, asOf);
        prefetchStudy(page.videos(), ctx.ip());
        ctx.json(page);
    }

    /**
     * Drops the video from the previous page (if one was fetched) and reorders this page's videos
     * for variety (FeedVariety); the lookahead video past the page stays at the end.
     */
    static List<Video> withVariety(List<Video> found, boolean startsWithPrevious) {
        Video before = null;
        List<Video> rest = found;
        if (startsWithPrevious && !found.isEmpty()) {
            before = found.get(0);
            rest = found.subList(1, found.size());
        }
        int shown = Math.min(rest.size(), PAGE_SIZE);
        List<Video> arranged = new ArrayList<>(FeedVariety.arrange(rest.subList(0, shown), before));
        arranged.addAll(rest.subList(shown, rest.size()));
        return arranged;
    }

    // Boosts are extra too: if working them out fails, the page is the plain shuffle. The pages
    // after it could then shift once, which the frontend copes with by skipping repeats.
    private List<FeedBoost> masteryBoosts(long viewerId, Instant asOf) {
        try {
            return boosts.boosts(viewerId, asOf);
        } catch (RuntimeException e) {
            log.warn("Couldn't work out the mastery boosts for a feed page", e);
            return List.of();
        }
    }

    /**
     * The moment a signed-in viewer's boosts are worked out at: the asOf they sent back if it's a
     * time in the last day, otherwise now (cut to milliseconds, so it comes back exactly). Only
     * something that isn't a whole number is a 400.
     */
    static Instant asOf(String param, Instant now) {
        Instant current = Instant.ofEpochMilli(now.toEpochMilli());
        long millis = NumberInput.wholeNumber(param, "asOf", current.toEpochMilli());
        if (millis > current.toEpochMilli() || millis < current.minus(MAX_AS_OF_AGE).toEpochMilli()) {
            return current;
        }
        return Instant.ofEpochMilli(millis);
    }

    // Summaries are extra: if lining them up fails (say the database hiccups), the feed still loads.
    private void prefetchStudy(List<Video> shown, String ip) {
        try {
            prefetcher.prefetch(shown.stream().map(Video::youtubeId).toList(), ip);
        } catch (RuntimeException e) {
            log.warn("Couldn't line up summaries for a feed page", e);
        }
    }

    /**
     * Reads the feed's query parameters. seed and page default to 0. Throws a 400 saying what's
     * wrong if the topics are missing or anything isn't a whole number in range.
     */
    static FeedQuery parseFeedQuery(String topicsParam, String seedParam, String pageParam) {
        return parseFeedQuery(topicsParam, seedParam, pageParam, null);
    }

    /** The same plus the length filter: missing is any, otherwise exactly any, short or long (VideoLength). */
    static FeedQuery parseFeedQuery(String topicsParam, String seedParam, String pageParam, String lengthParam) {
        List<Integer> topicIds = NumberInput.topicIds(topicsParam);
        long seed = NumberInput.wholeNumber(seedParam, "Seed", 0L);
        int page = NumberInput.wholeNumber(pageParam, "Page", 0, 0, MAX_PAGE);
        return new FeedQuery(topicIds, seed, page, VideoLength.parse(lengthParam));
    }

    /**
     * Whose votes shape the feed. A signed-in user's come from the database, and any vote parameters
     * they send are ignored, not trusted: the session decides. A guest's are checked here.
     */
    static FeedVotes feedVotes(Long userId, String dislikedParam, String likedParam) {
        if (userId != null) {
            return FeedVotes.ofUser(userId);
        }
        return FeedVotes.ofGuest(parseVideoIds(dislikedParam), parseVideoIds(likedParam));
    }

    /**
     * Reads a comma-separated list of video ids from a guest's feed request. Empty or missing means
     * none. Throws a 400 for anything that isn't a YouTube id, or for more than MAX_GUEST_VOTES.
     */
    static Set<String> parseVideoIds(String param) {
        if (param == null || param.isBlank()) {
            return Set.of();
        }
        // The split limit stops after one piece too many, so a long list isn't split all the way
        // just to be refused.
        String[] parts = param.split(",", MAX_GUEST_VOTES + 2);
        if (parts.length > MAX_GUEST_VOTES) {
            throw ApiException.badRequest("Too many votes.");
        }
        Set<String> ids = new LinkedHashSet<>();
        for (String part : parts) {
            if (!YouTubeClient.VIDEO_ID.matcher(part).matches()) {
                throw ApiException.badRequest(INVALID_VIDEO_ID);
            }
            ids.add(part);
        }
        return ids;
    }

    /**
     * Makes sure at least one topic was picked and every id is a real topic. Returns the ids with
     * duplicates removed, in the order they were given.
     */
    static Set<Integer> checkTopicIds(List<Integer> ids, Set<Integer> validIds) {
        if (ids == null || ids.isEmpty() || ids.stream().anyMatch(Objects::isNull)) {
            throw ApiException.badRequest(NumberInput.PICK_A_TOPIC);
        }
        // Same cap as the feed, so saving interests can't be used to send thousands of ids either.
        if (ids.size() > MAX_TOPICS_PER_REQUEST) {
            throw ApiException.badRequest(NumberInput.TOO_MANY_TOPICS);
        }
        Set<Integer> unique = new LinkedHashSet<>(ids);
        if (!validIds.containsAll(unique)) {
            throw ApiException.badRequest("Unknown topic.");
        }
        return unique;
    }

    /** Cuts the extra lookahead video off and works out the next page number. */
    static FeedPage toPage(List<Video> found, int page, boolean fetching) {
        return toPage(found, page, fetching, null);
    }

    /** The same, carrying the asOf the page was worked out at (null for guests). */
    static FeedPage toPage(List<Video> found, int page, boolean fetching, Instant asOf) {
        boolean hasMore = found.size() > PAGE_SIZE && page < MAX_PAGE;
        List<Video> shown = found.subList(0, Math.min(found.size(), PAGE_SIZE));
        return new FeedPage(shown, hasMore ? page + 1 : null, fetching, asOf == null ? null : asOf.toEpochMilli());
    }

    // Only looks up the ids that were sent, not the whole catalog (up to 2,000 topics), since this
    // runs on every feed page. Anything checkTopicIds refuses anyway skips the query. A typed topic
    // still waiting for its review only counts for someone who follows it, so to anyone else its id
    // is "Unknown topic." like an id that doesn't exist.
    private Set<Integer> knownTopicIds(List<Integer> ids, Long viewerId) {
        if (ids == null || ids.isEmpty() || ids.size() > MAX_TOPICS_PER_REQUEST
                || ids.stream().anyMatch(Objects::isNull)) {
            return Set.of();
        }
        return topics.existingIds(ids, viewerId);
    }

    /** The signed-in user's id, or null for a guest. */
    private Long viewerId(Context ctx) {
        return auth.currentUser(ctx).map(User::id).orElse(null);
    }

    /** The logged-in user, or a 401. */
    private User requireUser(Context ctx) {
        return auth.currentUser(ctx).orElseThrow(ApiException::notLoggedIn);
    }

    /** The signed-in user, with the request counted against both their IP and their account. */
    private User requireWriter(Context ctx) {
        String ipKey = writeLimit.checkIp(ctx);
        User user = requireUser(ctx);
        writeLimit.checkUser(ctx, ipKey, user.id());
        return user;
    }

    /**
     * Returns the id if it looks like a YouTube video id, otherwise throws a 400. Shared by every
     * controller that takes one.
     */
    public static String checkYoutubeId(String youtubeId) {
        if (youtubeId == null || !YouTubeClient.VIDEO_ID.matcher(youtubeId).matches()) {
            throw ApiException.badRequest(INVALID_VIDEO_ID);
        }
        return youtubeId;
    }

    /** "liked" or "disliked", exactly; anything else is a 400. */
    static String checkFeedback(String feedback) {
        if (!LIKED.equals(feedback) && !DISLIKED.equals(feedback)) {
            throw ApiException.badRequest("Feedback must be liked or disliked.");
        }
        return feedback;
    }
}
