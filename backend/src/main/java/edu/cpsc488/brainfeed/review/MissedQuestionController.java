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
import edu.cpsc488.brainfeed.feed.NumberInput;
import edu.cpsc488.brainfeed.study.StudyController;
import edu.cpsc488.brainfeed.study.StudyMaterial;
import io.javalin.config.RoutesConfig;
import io.javalin.http.Context;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

/**
 * "Review what you missed" (endpoints and rules: "Missed questions API" in docs/api.md).
 * <ul>
 *   <li>GET /api/me/missed-questions: the caller's wrong first answers, grouped by topic, without
 *       the answers, each with when it's due for review (the same rule as the due list).</li>
 *   <li>POST /api/me/missed-questions/{youtubeId}/answers: checks a retry on the server. A correct
 *       one takes the question off the list; a wrong one pushes its next review back
 *       ({@link ReviewSchedule}). It never earns points.</li>
 *   <li>GET /api/me/review/due: the few missed questions due for review now, for the feed's
 *       Review cards, without the answers.</li>
 * </ul>
 * Both need a login. The user always comes from the session, never the body.
 */
public class MissedQuestionController {

    // Same budget as first answers (StudyController), but counted separately, so reviewing doesn't
    // eat into answering new quizzes.
    static final int RETRIES_PER_USER_PER_MINUTE = 30;
    static final int RETRIES_PER_IP_PER_MINUTE = 120;
    // A feed asks for a few at a time (one card per 10 videos); MAX_DUE is plenty for a long session.
    static final int DEFAULT_DUE = 5;
    // One message for every reason, so nobody can tell someone else's miss from a missing one.
    static final String NOT_IN_LIST = "That question isn't in your review list.";

    /**
     * The retry body: {"question": 0-4, "choice": 0-3, or 0-1 on a true/false question (the
     * repository refuses 2-3 there with a 400)}. Read as JSON nodes so "1", 1.5 and null are refused.
     */
    record AnswerRequest(JsonNode question, JsonNode choice) {
    }

    private final MissedQuestionRepository repository;
    private final Function<Context, Optional<User>> currentUser;
    private final LoginRateLimiter perUser = new LoginRateLimiter(RETRIES_PER_USER_PER_MINUTE, Duration.ofMinutes(1));
    private final LoginRateLimiter perIp = new LoginRateLimiter(RETRIES_PER_IP_PER_MINUTE, Duration.ofMinutes(1));
    // The list is read once per visit to the Review tab; this only stops a flood (see FeedController).
    private final RequestLimit listLimit = RequestLimit.perIp("missed_questions_reads_rate_limited",
            FeedController.READS_PER_IP_PER_MINUTE, FeedController.SLOW_DOWN);
    // Read when the feed opens and as it loads more pages; counted apart from the Review tab's list.
    private final RequestLimit dueLimit = RequestLimit.perIp("review_due_reads_rate_limited",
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
        routes.get("/api/me/review/due", this::handleDue);
    }

    /** The logged-in user, or a 401. */
    private User requireUser(Context ctx) {
        return currentUser.apply(ctx).orElseThrow(ApiException::notLoggedIn);
    }

    /** GET /api/me/missed-questions: the user's uncleared misses grouped by topic, with due times, without answers. */
    private void handleList(Context ctx) {
        listLimit.checkIp(ctx);
        ctx.json(repository.list(requireUser(ctx).id()));
    }

    /** POST /api/me/missed-questions/{youtubeId}/answers: checks a retry; a correct one clears it. */
    private void handleRetry(Context ctx) {
        User user = requireUser(ctx);
        limit(ctx, user);

        String youtubeId = FeedController.checkYoutubeId(ctx.pathParam("youtubeId"));
        AnswerRequest request = RequestBodies.parse(ctx, AnswerRequest.class);
        int questionIndex = NumberInput.index(request.question(), StudyMaterial.MAX_QUESTIONS, "Question");
        int choice = NumberInput.index(request.choice(), StudyMaterial.OPTIONS, "Choice");

        MissedQuestionRepository.Retry retry = repository.retry(user.id(), youtubeId, questionIndex, choice)
                .orElseThrow(() -> ApiException.notFound(NOT_IN_LIST));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("correct", retry.correct());
        body.put("answerIndex", retry.answerIndex());
        body.put("explanation", retry.explanation());
        body.put("cleared", retry.cleared());
        body.put("dueAt", retry.dueAt());
        ctx.json(body);
    }

    /** GET /api/me/review/due?limit=1-20: missed questions due now, oldest first, without answers. */
    private void handleDue(Context ctx) {
        dueLimit.checkIp(ctx);
        User user = requireUser(ctx);
        int limit = NumberInput.wholeNumber(ctx.queryParam("limit"), "Limit", DEFAULT_DUE, 1,
                MissedQuestionRepository.MAX_DUE);
        ctx.json(Map.of("questions", repository.due(user.id(), limit)));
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
            throw ApiException.tooManyRequests(StudyController.ANSWERING_TOO_FAST);
        }
    }
}
