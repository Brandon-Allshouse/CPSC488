package edu.cpsc488.brainfeed.learning;

import com.fasterxml.jackson.databind.JsonNode;
import edu.cpsc488.brainfeed.ApiException;
import edu.cpsc488.brainfeed.RequestBodies;
import edu.cpsc488.brainfeed.RequestLimit;
import edu.cpsc488.brainfeed.auth.AuthController;
import edu.cpsc488.brainfeed.auth.User;
import edu.cpsc488.brainfeed.feed.FeedController;
import io.javalin.config.RoutesConfig;
import io.javalin.http.Context;

import java.util.Optional;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * Study notebook progress (/api/me/learning-progress). The user always comes from the session
 * cookie, never the request. App.java's CSRF, JSON and size checks apply as usual.
 */
public class LearningProgressController {
    private static final Pattern VIDEO_ID = Pattern.compile("[A-Za-z0-9_-]{11}");
    private final LearningProgressService service;
    private final Function<Context, Optional<User>> currentUser;
    // Same numbers as the feed's reads and writes (see FeedController). The export counts as a read.
    private final RequestLimit readLimit = RequestLimit.perIp("learning_progress_reads_rate_limited",
            FeedController.READS_PER_IP_PER_MINUTE, FeedController.SLOW_DOWN);
    private final RequestLimit writeLimit = RequestLimit.perIpAndUser("learning_progress_writes_rate_limited",
            FeedController.WRITES_PER_IP_PER_MINUTE, FeedController.WRITES_PER_USER_PER_MINUTE,
            FeedController.SLOW_DOWN_CHANGES);

    /** Wired up in App; the user comes from the session cookie. */
    public LearningProgressController(LearningProgressService service, AuthController auth) {
        this(service, auth::currentUser);
    }

    /** Lets tests stand in for the session lookup. */
    LearningProgressController(LearningProgressService service, Function<Context, Optional<User>> currentUser) {
        this.service = service;
        this.currentUser = currentUser;
    }

    /** Adds the four learning progress routes. */
    public void register(RoutesConfig routes) {
        routes.get("/api/me/learning-progress", this::handleList);
        routes.get("/api/me/learning-progress/export", this::handleExport);
        routes.put("/api/me/learning-progress/{youtubeId}", this::handleStatus);
        routes.post("/api/me/learning-progress/{youtubeId}/review", this::handleReview);
    }

    /** The logged-in user, or a 401. */
    private User requireUser(Context context) {
        return currentUser.apply(context).orElseThrow(() -> ApiException.unauthorized("Not logged in."));
    }

    // Counted before the session lookup and the input checks, so a flood of junk is limited too.
    private User requireReader(Context context) {
        readLimit.checkIp(context);
        return requireUser(context);
    }

    /** Checks the write limit per IP, then the session, then per account. 401 without a login. */
    private User requireWriter(Context context) {
        String ipKey = writeLimit.checkIp(context);
        User user = requireUser(context);
        writeLimit.checkUser(context, ipKey, user.id());
        return user;
    }

    /** GET /api/me/learning-progress: every notebook video with its status, due reviews first. */
    private void handleList(Context context) {
        context.json(service.snapshot(requireReader(context).id()));
    }

    /** Built in memory, not in a temp file, so no copy of someone's notebook is left on disk. */
    private void handleExport(Context context) {
        User user = requireReader(context);
        byte[] csv = LearningProgressCsv.encode(service.snapshot(user.id()));
        context.contentType("text/csv; charset=utf-8");
        context.header("Content-Disposition", "attachment; filename=\"brainfeed-learning-progress.csv\"");
        context.result(csv);
    }

    /** PUT /api/me/learning-progress/{youtubeId}: sets planned, in_progress or completed. 204. */
    private void handleStatus(Context context) {
        User user = requireWriter(context);
        String youtubeId = validateVideoId(context.pathParam("youtubeId"));
        String status = readStatus(RequestBodies.parse(context, JsonNode.class));
        service.setStatus(user.id(), youtubeId, status);
        context.status(204);
    }

    /** POST /api/me/learning-progress/{youtubeId}/review: marks a completed video reviewed now. 204. */
    private void handleReview(Context context) {
        User user = requireWriter(context);
        String youtubeId = validateVideoId(context.pathParam("youtubeId"));
        // The time comes from the server and the user from the session. A body is refused rather
        // than ignored, so no client can think it set either one.
        if (!context.body().isBlank()) {
            throw ApiException.badRequest("Send no body when marking a review.");
        }
        service.review(user.id(), youtubeId);
        context.status(204);
    }

    /** The body must be exactly {"status": "..."}. Extra fields are a 400 rather than silently ignored. */
    static String readStatus(JsonNode body) {
        if (body == null || !body.isObject() || body.size() != 1 || !body.has("status")
                || !body.get("status").isTextual()) {
            throw ApiException.badRequest("Send only a status as text.");
        }
        return LearningProgressService.validateStatus(body.get("status").textValue());
    }

    /** YouTube ids are 11 letters, digits, - or _. Anything else is a 400 before any query runs. */
    static String validateVideoId(String youtubeId) {
        if (youtubeId == null || !VIDEO_ID.matcher(youtubeId).matches()) {
            throw ApiException.badRequest("Invalid video id.");
        }
        return youtubeId;
    }
}
