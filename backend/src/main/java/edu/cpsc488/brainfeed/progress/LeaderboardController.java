package edu.cpsc488.brainfeed.progress;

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

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * GET /api/leaderboard: the top 20 for this week and for all time, plus the caller's own row
 * (see "How scoring works" in docs/api.md). GET and PUT /api/me/leaderboard-visibility: the
 * signed-in user's "Show me on the leaderboard" setting (SECURITY.md gap 15).
 *
 * <p>Public, so guests can see what they'd be playing for. It only ever shows usernames, points,
 * correct answers and streaks: never emails, IPs or user ids. The caller's own row comes from the
 * session cookie, not from anything in the request.
 */
public class LeaderboardController {

    // Each request ranks everyone twice (this week and all time), and the all-time one sums every
    // answer ever given, so one IP can't keep the database busy with it. Refreshing by hand never
    // gets near this.
    static final int PER_IP_PER_MINUTE = 30;

    private final LeaderboardRepository repository;
    private final AuthController auth;
    private final Clock clock;
    private final LoginRateLimiter perIp = new LoginRateLimiter(PER_IP_PER_MINUTE, Duration.ofMinutes(1));
    // Each change writes a security log line, which isn't muted like failures are, so without a
    // limit someone could fill the log by flipping the switch. Same numbers as other settings.
    private final RequestLimit visibilityLimit = RequestLimit.perIpAndUser("leaderboard_visibility_rate_limited",
            FeedController.WRITES_PER_IP_PER_MINUTE, FeedController.WRITES_PER_USER_PER_MINUTE,
            FeedController.SLOW_DOWN_CHANGES);
    private final RequestLimit visibilityReadLimit = RequestLimit.perIp("leaderboard_visibility_reads_rate_limited",
            FeedController.READS_PER_IP_PER_MINUTE, FeedController.SLOW_DOWN);

    /** Wired up in App. */
    public LeaderboardController(LeaderboardRepository repository, AuthController auth) {
        this(repository, auth, Clock.systemUTC());
    }

    /** Tests pass a fixed clock to pin down "this week". */
    LeaderboardController(LeaderboardRepository repository, AuthController auth, Clock clock) {
        this.repository = repository;
        this.auth = auth;
        this.clock = clock;
    }

    /** Adds the leaderboard and leaderboard-visibility routes. */
    public void register(RoutesConfig routes) {
        routes.get("/api/leaderboard", this::handleGet);
        routes.get("/api/me/leaderboard-visibility", this::handleGetVisibility);
        routes.put("/api/me/leaderboard-visibility", this::handlePutVisibility);
    }

    /** {"showOnLeaderboard": true}. Read as a JSON node so "true", 1 and null are refused. */
    record VisibilityRequest(JsonNode showOnLeaderboard) {
    }

    /** The logged-in user, or a 401. */
    private User requireUser(Context ctx) {
        return auth.currentUser(ctx).orElseThrow(() -> ApiException.unauthorized("Not logged in."));
    }

    /** GET /api/me/leaderboard-visibility: {showOnLeaderboard} for the signed-in user. */
    private void handleGetVisibility(Context ctx) {
        visibilityReadLimit.checkIp(ctx);
        User user = requireUser(ctx);
        ctx.json(Map.of("showOnLeaderboard", repository.shownOnLeaderboard(user.id())));
    }

    /** PUT /api/me/leaderboard-visibility: saves the setting and writes a security log line. */
    private void handlePutVisibility(Context ctx) {
        String ipKey = visibilityLimit.checkIp(ctx);
        User user = requireUser(ctx);
        visibilityLimit.checkUser(ctx, ipKey, user.id());
        JsonNode show = RequestBodies.parse(ctx, VisibilityRequest.class).showOnLeaderboard();
        if (show == null || !show.isBoolean()) {
            throw ApiException.badRequest("showOnLeaderboard must be true or false.");
        }
        if (!repository.setShownOnLeaderboard(user.id(), show.booleanValue())) {
            throw ApiException.unauthorized("Not logged in.");
        }
        SecurityLog.success("leaderboard_visibility", ctx, user.id(), "show=" + show.booleanValue());
        ctx.json(Map.of("showOnLeaderboard", show.booleanValue()));
    }

    /** GET /api/leaderboard: this week's and the all-time board and the hidden flag. Open to guests. */
    private void handleGet(Context ctx) {
        if (!perIp.tryRecord("ip:" + ClientIp.limitKey(ctx.ip()))) {
            SecurityLog.failure("leaderboard_rate_limited", ctx, null, "too many leaderboard requests");
            throw ApiException.tooManyRequests("Too many requests. Wait a minute and try again.");
        }

        Instant now = clock.instant();
        LocalDate today = LocalDate.ofInstant(now, ZoneOffset.UTC);
        Instant weekStart = LeaderboardRepository.weekStart(now);
        Optional<User> user = auth.currentUser(ctx);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("weekStart", weekStart.toString());
        body.put("week", board(weekStart, today, user));
        body.put("allTime", board(Instant.EPOCH, today, user));
        // true when the viewer turned "Show me on the leaderboard" off, so the page can say only
        // they see their place; always false for guests
        body.put("hidden", user.isPresent() && !repository.shownOnLeaderboard(user.get().id()));
        ctx.json(body);
    }

    /** One period's board as JSON: the top list and the caller's own row ("you"). */
    private Map<String, Object> board(Instant since, LocalDate today, Optional<User> user) {
        LeaderboardRepository.Board found = repository.board(since, today, user.map(User::id).orElse(null));
        Map<String, Object> board = new LinkedHashMap<>();
        board.put("top", found.top());
        // null for guests; a signed-in user with no points gets rank null
        board.put("you", found.you());
        return board;
    }
}
