package edu.cpsc488.brainfeed.review;

import com.fasterxml.jackson.databind.JsonNode;
import edu.cpsc488.brainfeed.ApiException;
import edu.cpsc488.brainfeed.ClientIp;
import edu.cpsc488.brainfeed.RequestBodies;
import edu.cpsc488.brainfeed.RequestLimit;
import edu.cpsc488.brainfeed.auth.AuthController;
import edu.cpsc488.brainfeed.auth.LoginRateLimiter;
import edu.cpsc488.brainfeed.auth.SecurityLog;
import edu.cpsc488.brainfeed.auth.User;
import edu.cpsc488.brainfeed.feed.FeedController;
import io.javalin.config.RoutesConfig;
import io.javalin.http.Context;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * "Review what you missed" (endpoints and rules: "Missed questions API" in docs/api.md).
 * <ul>
 *   <li>GET /api/me/missed-questions: the caller's wrong first answers, grouped by topic, without
 *       the answers.</li>
 *   <li>POST /api/me/missed-questions/{youtubeId}/answers: checks a retry on the server. A correct
 *       one takes the question off the list; it never earns points.</li>
 * </ul>
 * Both need a login. The user always comes from the session, never the body.
 */
public class MissedQuestionController {

    private static final Pattern YOUTUBE_ID = Pattern.compile("^[A-Za-z0-9_-]{11}$");
    // Same budget as first answers (StudyController), but counted separately, so reviewing doesn't
    // eat into answering new quizzes.
    static final int RETRIES_PER_USER_PER_MINUTE = 30;
    static final int RETRIES_PER_IP_PER_MINUTE = 120;
    // Matches the CHECKs on question_index and choice in R__schema.sql.
    private static final int MAX_QUESTIONS = 3;
    private static final int OPTIONS = 4;
    // One message for every reason, so nobody can tell someone else's miss from a missing one.
    static final String NOT_IN_LIST = "That question isn't in your review list.";

    /** The retry body: {"question": 0-2, "choice": 0-3}. Read as JSON nodes so "1", 1.5 and null are refused. */
    record AnswerRequest(JsonNode question, JsonNode choice) {
    }

    private final MissedQuestionRepository repository;
    private final Function<Context, Optional<User>> currentUser;
    private final LoginRateLimiter perUser = new LoginRateLimiter(RETRIES_PER_USER_PER_MINUTE, Duration.ofMinutes(1));
    private final LoginRateLimiter perIp = new LoginRateLimiter(RETRIES_PER_IP_PER_MINUTE, Duration.ofMinutes(1));
    // The list is read once per visit to the Review tab; this only stops a flood (see FeedController).
    private final RequestLimit listLimit = RequestLimit.perIp("missed_questions_reads_rate_limited",
            FeedController.READS_PER_IP_PER_MINUTE, FeedController.SLOW_DOWN);

    /** Wired up in App; the user comes from the session cookie. */
    public MissedQuestionController(MissedQuestionRepository repository, AuthController auth) {
        this(repository, auth::currentUser);
    }

    /** Lets tests stand in for the session lookup. */
    MissedQuestionController(MissedQuestionRepository repository, Function<Context, Optional<User>> currentUser) {
        this.repository = repository;
        this.currentUser = currentUser;
    }

    /** Adds the list and retry routes. */
    public void register(RoutesConfig routes) {
        routes.get("/api/me/missed-questions", this::handleList);
        routes.post("/api/me/missed-questions/{youtubeId}/answers", this::handleRetry);
    }

    /** The logged-in user, or a 401. */
    private User requireUser(Context ctx) {
        return currentUser.apply(ctx).orElseThrow(() -> ApiException.unauthorized("Not logged in."));
    }

    /** GET /api/me/missed-questions: the user's uncleared misses grouped by topic, without answers. */
    private void handleList(Context ctx) {
        listLimit.checkIp(ctx);
        ctx.json(repository.list(requireUser(ctx).id()));
    }

    /** POST /api/me/missed-questions/{youtubeId}/answers: checks a retry; a correct one clears it. */
    private void handleRetry(Context ctx) {
        User user = requireUser(ctx);
        limit(ctx, user);

        String youtubeId = youtubeId(ctx.pathParam("youtubeId"));
        AnswerRequest request = RequestBodies.parse(ctx, AnswerRequest.class);
        int questionIndex = smallInt(request.question(), MAX_QUESTIONS, "question");
        int choice = smallInt(request.choice(), OPTIONS, "choice");

        MissedQuestionRepository.Retry retry = repository.retry(user.id(), youtubeId, questionIndex, choice)
                .orElseThrow(() -> ApiException.notFound(NOT_IN_LIST));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("correct", retry.correct());
        body.put("answerIndex", retry.answerIndex());
        body.put("explanation", retry.explanation());
        body.put("cleared", retry.cleared());
        ctx.json(body);
    }

    // Counted before the input is checked, so a flood of bad requests is limited too. Each limit is
    // checked and counted in one step, so a burst can't overshoot it; a retry refused by the
    // account limit gives the IP its count back.
    private void limit(Context ctx, User user) {
        String ipKey = "ip:" + ClientIp.limitKey(ctx.ip());
        boolean allowed = perIp.tryRecord(ipKey);
        if (allowed && !perUser.tryRecord("user:" + user.id())) {
            perIp.undoLast(ipKey);
            allowed = false;
        }
        if (!allowed) {
            SecurityLog.failure("missed_question_retry_rate_limited", ctx, user.id(), "too many retries");
            throw ApiException.tooManyRequests("You're answering very fast. Wait a minute and try again.");
        }
    }

    /** YouTube ids are 11 letters, digits, - or _. Anything else is a 400. */
    static String youtubeId(String value) {
        if (value == null || !YOUTUBE_ID.matcher(value).matches()) {
            throw ApiException.badRequest("Invalid video id.");
        }
        return value;
    }

    /** A whole number from 0 to below {@code limit}. Strings, decimals, null and big numbers are a 400. */
    static int smallInt(JsonNode node, int limit, String name) {
        if (node == null || !node.isIntegralNumber() || !node.canConvertToInt()
                || node.intValue() < 0 || node.intValue() >= limit) {
            throw ApiException.badRequest("Invalid " + name + ".");
        }
        return node.intValue();
    }
}
