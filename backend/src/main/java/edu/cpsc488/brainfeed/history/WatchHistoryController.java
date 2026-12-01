package edu.cpsc488.brainfeed.history;

import edu.cpsc488.brainfeed.ApiException;
import edu.cpsc488.brainfeed.RequestLimit;
import edu.cpsc488.brainfeed.auth.AuthController;
import edu.cpsc488.brainfeed.auth.User;
import edu.cpsc488.brainfeed.feed.FeedController;
import io.javalin.config.RoutesConfig;
import io.javalin.http.Context;

import java.util.Map;

/**
 * The logged-in user's watch history: the videos they pressed play on, newest first. The request
 * and response shapes are in docs/api.md ("Watch history API").
 *
 * <p>Every endpoint needs a login and only touches that user's own history. The user comes from
 * the session cookie, so there's no user id in the request to tamper with. Nobody else can see a
 * user's history, admins included.
 */
public class WatchHistoryController {

    /** How many videos each user's history keeps. */
    public static final int LIMIT = 25;

    private final WatchHistoryRepository history;
    private final AuthController auth;
    // Same numbers as the feed's reads and writes (see FeedController): far above what pressing
    // play does, but a script can't keep the database busy.
    private final RequestLimit readLimit = RequestLimit.perIp("history_reads_rate_limited",
            FeedController.READS_PER_IP_PER_MINUTE, FeedController.SLOW_DOWN);
    private final RequestLimit writeLimit = RequestLimit.perIpAndUser("history_writes_rate_limited",
            FeedController.WRITES_PER_IP_PER_MINUTE, FeedController.WRITES_PER_USER_PER_MINUTE,
            FeedController.SLOW_DOWN_CHANGES);

    /** Wired up in App. */
    public WatchHistoryController(WatchHistoryRepository history, AuthController auth) {
        this.history = history;
        this.auth = auth;
    }

    /** Adds the /api/me/watch-history routes. */
    public void register(RoutesConfig routes) {
        routes.get("/api/me/watch-history", this::handleList);
        routes.put("/api/me/watch-history/{youtubeId}", this::handleRecord);
        routes.delete("/api/me/watch-history/{youtubeId}", this::handleRemove);
        routes.delete("/api/me/watch-history", this::handleClear);
    }

    /** GET /api/me/watch-history: the user's newest {@link #LIMIT} played videos, newest first. */
    private void handleList(Context ctx) {
        readLimit.checkIp(ctx);
        User user = requireUser(ctx);
        ctx.json(Map.of("videos", history.list(user.id()), "limit", LIMIT));
    }

    /** Called when the user presses play. PUT, because recording the same video twice is harmless. */
    private void handleRecord(Context ctx) {
        User user = requireWriter(ctx);
        String youtubeId = FeedController.checkYoutubeId(ctx.pathParam("youtubeId"));
        if (!history.record(user.id(), youtubeId)) {
            throw ApiException.notFound("Video not found.");
        }
        ctx.status(204);
    }

    /** DELETE /api/me/watch-history/{youtubeId}: removes one video. 404 if it wasn't in the history. */
    private void handleRemove(Context ctx) {
        User user = requireWriter(ctx);
        String youtubeId = FeedController.checkYoutubeId(ctx.pathParam("youtubeId"));
        if (!history.remove(user.id(), youtubeId)) {
            throw ApiException.notFound("That video isn't in your history.");
        }
        ctx.status(204);
    }

    /** DELETE /api/me/watch-history: clears the user's whole history. */
    private void handleClear(Context ctx) {
        User user = requireWriter(ctx);
        history.clear(user.id());
        ctx.status(204);
    }

    /** The logged-in user, or a 401. */
    private User requireUser(Context ctx) {
        return auth.currentUser(ctx).orElseThrow(() -> ApiException.unauthorized("Not logged in."));
    }

    // Counted before the session lookup and the input checks, so a flood of junk is limited too.
    private User requireWriter(Context ctx) {
        String ipKey = writeLimit.checkIp(ctx);
        User user = requireUser(ctx);
        writeLimit.checkUser(ctx, ipKey, user.id());
        return user;
    }
}
