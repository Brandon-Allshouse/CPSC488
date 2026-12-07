package edu.cpsc488.brainfeed.quickcheck;

import com.fasterxml.jackson.databind.JsonNode;
import edu.cpsc488.brainfeed.ApiException;
import edu.cpsc488.brainfeed.RequestBodies;
import edu.cpsc488.brainfeed.RequestLimit;
import edu.cpsc488.brainfeed.auth.AuthController;
import edu.cpsc488.brainfeed.auth.User;
import edu.cpsc488.brainfeed.feed.FeedController;
import edu.cpsc488.brainfeed.feed.NumberInput;
import io.javalin.config.RoutesConfig;
import io.javalin.http.Context;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/**
 * The feed's Quick check cards ("Quick checks API" in docs/api.md):
 * <ul>
 *   <li>GET /api/quick-checks?topics=&seed=&limit=: a few questions about the topics a feed is
 *       built from, without their answers</li>
 *   <li>POST /api/quick-checks/{id}/answer with { choice }: checks the answer on the server and
 *       only then sends the right option and the explanation</li>
 * </ul>
 * Public like the feed, so guests can practise too. Practice only: no points, no streak, no
 * leaderboard. A signed-in user's first answer is kept, so the question isn't shown to them again
 * for a while and a right first answer counts once toward their daily goal. Only reads questions
 * {@link QuickCheckWriter} already wrote, so it never starts any model work.
 */
public class QuickCheckController {

    // One card per 10 videos, so 10 covers 100 videos of scrolling; the feed asks again for more.
    static final int MAX_LIMIT = 20;
    static final int DEFAULT_LIMIT = 10;
    // The same numbers as video quiz answers (StudyController): enough to answer as fast as anyone reads.
    static final int ANSWERS_PER_USER_PER_MINUTE = 30;
    static final int ANSWERS_PER_IP_PER_MINUTE = 120;
    static final String NOT_FOUND = "That question isn't available any more. Scroll on for more.";

    /** The parsed query: 1-200 topic ids, a seed and how many questions. */
    record ChecksQuery(Set<Integer> topicIds, long seed, int limit) {
    }

    /** The answer body: {"choice": 0-3}. Read as a JSON node so "1", 1.5 and null are refused. */
    record AnswerRequest(JsonNode choice) {
    }

    private final QuickCheckRepository repository;
    private final Function<Context, Optional<User>> currentUser;
    // The feed asks about once per visit; the same generous numbers as the other feed reads.
    private final RequestLimit readLimit = RequestLimit.perIpAndUser("quick_check_reads_rate_limited",
            FeedController.READS_PER_IP_PER_MINUTE, FeedController.WRITES_PER_USER_PER_MINUTE, FeedController.SLOW_DOWN);
    private final RequestLimit answerLimit = RequestLimit.perIpAndUser("quick_check_answers_rate_limited",
            ANSWERS_PER_IP_PER_MINUTE, ANSWERS_PER_USER_PER_MINUTE, FeedController.SLOW_DOWN);

    /** Wired up in App; the user comes from the session cookie. */
    public QuickCheckController(QuickCheckRepository repository, AuthController auth) {
        this(repository, auth::currentUser);
    }

    /** Lets tests stand in for the session lookup. */
    QuickCheckController(QuickCheckRepository repository, Function<Context, Optional<User>> currentUser) {
        this.repository = repository;
        this.currentUser = currentUser;
    }

    /** Adds the two routes. */
    public void register(RoutesConfig routes) {
        routes.get("/api/quick-checks", this::handleList);
        routes.post("/api/quick-checks/{checkId}/answer", this::handleAnswer);
    }

    /** GET /api/quick-checks: questions for the feed, never with answers. */
    private void handleList(Context ctx) {
        Optional<User> user = limited(ctx, readLimit);
        ChecksQuery query = parseQuery(ctx.queryParam("topics"), ctx.queryParam("seed"), ctx.queryParam("limit"));
        List<QuickCheckRepository.FeedCheck> checks = repository.forTopics(query.topicIds(),
                user.map(User::id).orElse(null), query.seed(), query.limit());
        ctx.json(body(checks, user.isPresent()));
    }

    /** POST /api/quick-checks/{checkId}/answer: right or wrong, then the answer and explanation. */
    private void handleAnswer(Context ctx) {
        Optional<User> user = limited(ctx, answerLimit);
        long checkId = parseCheckId(ctx.pathParam("checkId"));
        int choice = NumberInput.index(RequestBodies.parse(ctx, AnswerRequest.class).choice(),
                QuickCheckParser.OPTIONS, "Choice");
        QuickCheckRepository.Answerable check = repository.findShown(checkId)
                .orElseThrow(() -> ApiException.notFound(NOT_FOUND));
        boolean correct = choice == check.answerIndex();
        boolean first = user.isPresent() && repository.recordAnswer(user.get().id(), checkId, choice, correct);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("correct", correct);
        body.put("answerIndex", check.answerIndex());
        body.put("explanation", check.explanation());
        body.put("signedIn", user.isPresent());
        // a right first answer is the only kind that counts toward the daily goal
        body.put("countsTowardGoal", first && correct);
        ctx.json(body);
    }

    /**
     * Counts the request per IP before anything else (even the session lookup), then per account
     * for a signed-in caller, so floods of bad requests are limited too. Returns the caller.
     */
    private Optional<User> limited(Context ctx, RequestLimit limit) {
        String ipKey = limit.checkIp(ctx);
        Optional<User> user = currentUser.apply(ctx);
        user.ifPresent(u -> limit.checkUser(ctx, ipKey, u.id()));
        return user;
    }

    /**
     * The response: the questions with their options and where they came from, but never the
     * answer or the explanation. Text came from the LLM and titles from the source sites: plain
     * text only.
     */
    static Map<String, Object> body(List<QuickCheckRepository.FeedCheck> checks, boolean signedIn) {
        List<Map<String, Object>> list = checks.stream().map(check -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", check.id());
            item.put("question", check.question());
            item.put("options", check.options());
            item.put("topicId", check.topicId());
            item.put("topicName", check.topicName());
            item.put("source", check.source());
            item.put("sourceName", check.sourceName());
            item.put("license", check.license());
            item.put("licenseUrl", check.licenseUrl());
            item.put("title", check.title());
            item.put("url", check.url());
            return item;
        }).toList();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("signedIn", signedIn);
        body.put("checks", list);
        return body;
    }

    /**
     * The same topic and seed rules as the feed and /api/flashcards (see NumberInput), plus an
     * optional limit (1 to {@link #MAX_LIMIT}); anything else is a 400 saying what's wrong.
     */
    static ChecksQuery parseQuery(String topicsParam, String seedParam, String limitParam) {
        Set<Integer> ids = new LinkedHashSet<>(NumberInput.topicIds(topicsParam));
        long seed = NumberInput.wholeNumber(seedParam, "Seed", 0L);
        int limit = NumberInput.wholeNumber(limitParam, "Limit", DEFAULT_LIMIT, 1, MAX_LIMIT);
        return new ChecksQuery(ids, seed, limit);
    }

    /** A question id from the URL: plain digits, at least 1, or a 400. */
    static long parseCheckId(String text) {
        Long id = NumberInput.parse(text);
        if (id == null || id < 1 || !text.equals(text.strip())) {
            throw ApiException.badRequest("Invalid question id.");
        }
        return id;
    }
}
