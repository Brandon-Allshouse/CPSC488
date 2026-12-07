package edu.cpsc488.brainfeed.goal;

import com.fasterxml.jackson.databind.JsonNode;
import edu.cpsc488.brainfeed.ApiException;
import edu.cpsc488.brainfeed.RequestBodies;
import edu.cpsc488.brainfeed.RequestLimit;
import edu.cpsc488.brainfeed.auth.AuthController;
import edu.cpsc488.brainfeed.auth.User;
import edu.cpsc488.brainfeed.feed.FeedController;
import edu.cpsc488.brainfeed.progress.StreakFreezes;
import io.javalin.config.RoutesConfig;
import io.javalin.http.Context;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

/**
 * The daily goal and streak freezes ("Daily goal API" in docs/api.md):
 * <ul>
 *   <li>GET /api/me/goal: the goal, today's learning actions, the streak and its freezes</li>
 *   <li>PUT /api/me/goal: {"dailyGoal": 3 | 5 | 10 | 20}</li>
 * </ul>
 * Both need a login and act on the user from the session. "Today" is the server's UTC day, and the
 * count comes from stored events ({@link LearningActions}), so nothing in a request can change it.
 */
public class GoalController {

    static final String BAD_GOAL = "Daily goal must be 3, 5, 10 or 20.";

    /** PUT body. A JsonNode, so "5", 5.0 and null are refused rather than converted. */
    record GoalRequest(JsonNode dailyGoal) {
    }

    private final GoalRepository goals;
    private final Function<Context, Optional<User>> currentUser;
    private final Clock clock;
    // Same numbers as the other personal settings and lists. The sidebar reads the goal after each
    // answer, which is nowhere near 600 a minute.
    private final RequestLimit readLimit = RequestLimit.perIp("goal_reads_rate_limited",
            FeedController.READS_PER_IP_PER_MINUTE, FeedController.SLOW_DOWN);
    private final RequestLimit writeLimit = RequestLimit.perIpAndUser("goal_writes_rate_limited",
            FeedController.WRITES_PER_IP_PER_MINUTE, FeedController.WRITES_PER_USER_PER_MINUTE,
            FeedController.SLOW_DOWN_CHANGES);

    /** Wired up in App; the user comes from the session cookie. */
    public GoalController(GoalRepository goals, AuthController auth) {
        this(goals, auth::currentUser, Clock.systemUTC());
    }

    /** Lets tests stand in for the session lookup and move the clock across midnight. */
    GoalController(GoalRepository goals, Function<Context, Optional<User>> currentUser, Clock clock) {
        this.goals = goals;
        this.currentUser = currentUser;
        this.clock = clock;
    }

    /** Adds the goal routes. */
    public void register(RoutesConfig routes) {
        routes.get("/api/me/goal", this::handleGet);
        routes.put("/api/me/goal", this::handlePut);
    }

    /** The logged-in user, or a 401. */
    private User requireUser(Context ctx) {
        return currentUser.apply(ctx).orElseThrow(ApiException::notLoggedIn);
    }

    /** GET /api/me/goal. */
    private void handleGet(Context ctx) {
        readLimit.checkIp(ctx);
        User user = requireUser(ctx);
        ctx.json(body(status(user)));
    }

    /** PUT /api/me/goal: saves one of the four goals and answers like GET. */
    private void handlePut(Context ctx) {
        String ipKey = writeLimit.checkIp(ctx);
        User user = requireUser(ctx);
        writeLimit.checkUser(ctx, ipKey, user.id());
        int goal = dailyGoal(RequestBodies.parse(ctx, GoalRequest.class).dailyGoal());
        if (!goals.setGoal(user.id(), goal)) {
            throw ApiException.notLoggedIn();
        }
        ctx.json(body(status(user)));
    }

    private GoalRepository.Status status(User user) {
        LocalDate today = LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC);
        // the account was deleted between the session check and here
        return goals.status(user.id(), today).orElseThrow(ApiException::notLoggedIn);
    }

    /** One of the allowed goals as a JSON whole number, otherwise a 400. */
    static int dailyGoal(JsonNode node) {
        if (node == null || !node.isIntegralNumber() || !node.canConvertToInt() || !DailyGoal.isAllowed(node.intValue())) {
            throw ApiException.badRequest(BAD_GOAL);
        }
        return node.intValue();
    }

    /** The response. Dates are plain "2026-12-05" strings: UTC days, not moments. */
    static Map<String, Object> body(GoalRepository.Status status) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("today", status.today().toString());
        body.put("dailyGoal", status.dailyGoal());
        body.put("choices", DailyGoal.CHOICES);
        body.put("doneToday", status.doneToday());
        body.put("met", status.met());
        body.put("streak", status.streak());
        body.put("freezesHeld", status.freezesHeld());
        body.put("maxFreezes", StreakFreezes.MAX_HELD);
        body.put("freezeEveryDays", StreakFreezes.EARN_EVERY_DAYS);
        List<String> used = status.freezesUsed().stream().map(LocalDate::toString).toList();
        body.put("freezesUsed", used);
        return body;
    }
}
