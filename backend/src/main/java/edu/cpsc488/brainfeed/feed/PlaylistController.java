package edu.cpsc488.brainfeed.feed;

import edu.cpsc488.brainfeed.ApiException;
import edu.cpsc488.brainfeed.RequestBodies;
import edu.cpsc488.brainfeed.RequestLimit;
import edu.cpsc488.brainfeed.auth.AuthController;
import edu.cpsc488.brainfeed.auth.User;
import io.javalin.config.RoutesConfig;
import io.javalin.http.Context;

import java.util.Map;

/**
 * Endpoints for saved videos: the user's playlists ("Watch later" plus their own). The request and
 * response shapes are in docs/api.md ("Playlists API").
 *
 * <p>All of them need a login and only touch the logged-in user's own playlists. The user comes
 * from the session cookie, and PlaylistRepository checks the playlist belongs to them, so a guessed
 * playlist id gets a 404.
 */
public class PlaylistController {

    static final int MAX_NAME = 50;

    /** JSON body of POST /api/me/playlists. Unknown fields are refused (see App). */
    record CreatePlaylistRequest(String name) {
    }

    private final PlaylistRepository playlists;
    private final AuthController auth;
    // Same numbers as the feed's reads and writes (see FeedController). Every change in the Save
    // menu is followed by a reload of the list, so reads are counted per IP only and the account
    // limit only counts the changes themselves.
    private final RequestLimit readLimit = RequestLimit.perIp("playlist_reads_rate_limited",
            FeedController.READS_PER_IP_PER_MINUTE, FeedController.SLOW_DOWN);
    private final RequestLimit writeLimit = RequestLimit.perIpAndUser("playlist_writes_rate_limited",
            FeedController.WRITES_PER_IP_PER_MINUTE, FeedController.WRITES_PER_USER_PER_MINUTE,
            FeedController.SLOW_DOWN_CHANGES);

    /** Wired up in App. */
    public PlaylistController(PlaylistRepository playlists, AuthController auth) {
        this.playlists = playlists;
        this.auth = auth;
    }

    /** Adds the /api/me/playlists routes. */
    public void register(RoutesConfig routes) {
        routes.get("/api/me/playlists", this::handleList);
        routes.post("/api/me/playlists", this::handleCreate);
        routes.delete("/api/me/playlists/{id}", this::handleDelete);
        routes.put("/api/me/playlists/{id}/videos/{youtubeId}", this::handleAddVideo);
        routes.delete("/api/me/playlists/{id}/videos/{youtubeId}", this::handleRemoveVideo);
    }

    /** GET /api/me/playlists: all the user's playlists with their videos, Watch later first. */
    private void handleList(Context ctx) {
        readLimit.checkIp(ctx);
        User user = requireUser(ctx);
        ctx.json(Map.of("playlists", playlists.list(user.id())));
    }

    /** POST /api/me/playlists: makes an empty playlist (201). 409 if the name is taken or they have 50. */
    private void handleCreate(Context ctx) {
        User user = requireWriter(ctx);
        CreatePlaylistRequest request = RequestBodies.parse(ctx, CreatePlaylistRequest.class);
        String name = checkName(request.name());
        ctx.status(201).json(Map.of("playlist", playlists.create(user.id(), name)));
    }

    /** DELETE /api/me/playlists/{id}: deletes it. 404 if it isn't theirs, or it's Watch later. */
    private void handleDelete(Context ctx) {
        User user = requireWriter(ctx);
        long id = parsePlaylistId(ctx.pathParam("id"));
        if (!playlists.delete(user.id(), id)) {
            throw ApiException.notFound("Playlist not found.");
        }
        ctx.status(204);
    }

    /**
     * PUT /api/me/playlists/{id}/videos/{youtubeId}: adds the video; already there is fine. 400 if
     * the video isn't in our database, 404 if the playlist isn't theirs, 409 if it's full.
     */
    private void handleAddVideo(Context ctx) {
        User user = requireWriter(ctx);
        long id = parsePlaylistId(ctx.pathParam("id"));
        String youtubeId = FeedController.checkYoutubeId(ctx.pathParam("youtubeId"));
        playlists.addVideo(user.id(), id, youtubeId);
        ctx.status(204);
    }

    /** DELETE /api/me/playlists/{id}/videos/{youtubeId}: removes it. 404 if the playlist isn't theirs. */
    private void handleRemoveVideo(Context ctx) {
        User user = requireWriter(ctx);
        long id = parsePlaylistId(ctx.pathParam("id"));
        String youtubeId = FeedController.checkYoutubeId(ctx.pathParam("youtubeId"));
        if (!playlists.removeVideo(user.id(), id, youtubeId)) {
            throw ApiException.notFound("Playlist not found.");
        }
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

    /** Trims the name and makes sure it's 1-50 characters on one line. */
    static String checkName(String name) {
        String trimmed = name == null ? "" : name.trim();
        if (trimmed.isEmpty()) {
            throw ApiException.badRequest("Give the playlist a name.");
        }
        if (trimmed.length() > MAX_NAME || trimmed.chars().anyMatch(Character::isISOControl)) {
            throw ApiException.badRequest("Playlist names must be at most " + MAX_NAME + " characters on one line.");
        }
        return trimmed;
    }

    /** A playlist id from the URL: a positive whole number, or a 400. */
    static long parsePlaylistId(String id) {
        try {
            long value = Long.parseLong(id);
            if (value > 0) {
                return value;
            }
        } catch (NumberFormatException e) {
            // falls through to the error below
        }
        throw ApiException.badRequest("Invalid playlist id.");
    }
}
