package edu.cpsc488.brainfeed.saved;

import edu.cpsc488.brainfeed.ApiException;
import edu.cpsc488.brainfeed.RequestLimit;
import edu.cpsc488.brainfeed.auth.AuthController;
import edu.cpsc488.brainfeed.auth.User;
import edu.cpsc488.brainfeed.feed.FeedController;
import io.javalin.config.RoutesConfig;
import io.javalin.http.Context;

import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * Endpoints for a logged-in user's saved videos (the Study notebook). The user always comes from the
 * session cookie, never from the request, so nobody can read or change another user's list.
 */
public class SavedVideoController {

    private static final Pattern YOUTUBE_ID =
            Pattern.compile("^[A-Za-z0-9_-]{11}$");

    private final SavedVideoRepository savedVideos;
    private final Function<Context, Optional<User>> currentUser;
    // Same numbers as the feed's reads and writes (see FeedController), counted per controller.
    private final RequestLimit readLimit = RequestLimit.perIp("notebook_reads_rate_limited",
            FeedController.READS_PER_IP_PER_MINUTE, FeedController.SLOW_DOWN);
    private final RequestLimit writeLimit = RequestLimit.perIpAndUser("notebook_writes_rate_limited",
            FeedController.WRITES_PER_IP_PER_MINUTE, FeedController.WRITES_PER_USER_PER_MINUTE,
            FeedController.SLOW_DOWN_CHANGES);

    /** Wired up in App; the user comes from the session cookie. */
    public SavedVideoController(SavedVideoRepository savedVideos, AuthController auth) {
        this(savedVideos, auth::currentUser);
    }

    // Lets tests pick the logged-in user without a real session.
    SavedVideoController(SavedVideoRepository savedVideos, Function<Context, Optional<User>> currentUser) {
        this.savedVideos = savedVideos;
        this.currentUser = currentUser;
    }

    /** Adds the list, save and remove routes. */
    public void register(RoutesConfig routes) {
        routes.get("/api/me/saved-videos", this::handleList);
        routes.post("/api/me/saved-videos/{youtubeId}", this::handleSave);
        routes.delete("/api/me/saved-videos/{youtubeId}", this::handleRemove);
    }

    /** GET /api/me/saved-videos: {videos}, newest saved first. */
    private void handleList(Context ctx) {
        readLimit.checkIp(ctx);
        User user = requireUser(ctx);

        ctx.json(Map.of(
                "videos",
                savedVideos.findByUser(user.id())
        ));
    }

    /** POST /api/me/saved-videos/{youtubeId}: saves it (again is fine). 404 for an unknown video. */
    private void handleSave(Context ctx) {
        User user = requireWriter(ctx);
        String youtubeId = validateYoutubeId(ctx.pathParam("youtubeId"));

        boolean found = savedVideos.save(user.id(), youtubeId);

        if (!found) {
            throw new ApiException(404, "Video not found.");
        }

        ctx.status(204);
    }

    /** DELETE /api/me/saved-videos/{youtubeId}: removes it, even if it wasn't saved. 204. */
    private void handleRemove(Context ctx) {
        User user = requireWriter(ctx);
        String youtubeId = validateYoutubeId(ctx.pathParam("youtubeId"));

        savedVideos.remove(user.id(), youtubeId);

        ctx.status(204);
    }

    /** The logged-in user, or a 401. */
    private User requireUser(Context ctx) {
        return currentUser.apply(ctx)
                .orElseThrow(() ->
                        ApiException.unauthorized("Not logged in."));
    }

    // Counted before the session lookup and the input checks, so a flood of junk is limited too.
    private User requireWriter(Context ctx) {
        String ipKey = writeLimit.checkIp(ctx);
        User user = requireUser(ctx);
        writeLimit.checkUser(ctx, ipKey, user.id());
        return user;
    }

    /** YouTube ids are 11 letters, digits, - or _. Anything else is a 400 before any query runs. */
    static String validateYoutubeId(String youtubeId) {
        if (youtubeId == null || !YOUTUBE_ID.matcher(youtubeId).matches()) {
            throw ApiException.badRequest("Invalid video id.");
        }

        return youtubeId;
    }
}
