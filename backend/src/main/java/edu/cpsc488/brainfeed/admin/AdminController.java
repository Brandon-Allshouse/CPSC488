package edu.cpsc488.brainfeed.admin;

import edu.cpsc488.brainfeed.ApiException;
import edu.cpsc488.brainfeed.RequestBodies;
import edu.cpsc488.brainfeed.RequestLimit;
import edu.cpsc488.brainfeed.auth.AuthController;
import edu.cpsc488.brainfeed.auth.SecurityLog;
import edu.cpsc488.brainfeed.auth.SecurityLogFile;
import edu.cpsc488.brainfeed.auth.User;
import edu.cpsc488.brainfeed.feed.FeedController;
import edu.cpsc488.brainfeed.feed.NumberInput;
import edu.cpsc488.brainfeed.reading.Source;
import io.javalin.config.RoutesConfig;
import io.javalin.http.Context;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Endpoints behind the admin page: ban and unban users and videos, search for them, remove
 * AI-added topics, handle reported quizzes, refresh or hide Quick reads, and read the admin
 * action log and the security log. The request and response shapes are in docs/api.md ("Admin API").
 *
 * <p>Every route under /api/admin/ goes through {@link #requireAdmin} first, including any added
 * later, so a new admin endpoint can't accidentally be left open. The admin flag is re-read from
 * the database on each request, so removing someone's admin access works right away.
 *
 * <p>Admins also need two-step verification on (NIST SP 800-63B rev. 4 §2.2, AAL2; OWASP ASVS
 * 4.0 V2.8). An admin can see every user's email and ban anyone who isn't an admin, so a guessed
 * or reused password alone mustn't be enough. Turning two-step on ends every other session, so an
 * admin session that passes this check is one that gave a code.
 */
public class AdminController {

    static final int MAX_REASON = 200;
    static final int MAX_SEARCH = 100;
    static final int SEARCH_LIMIT = 50;
    static final int LIST_LIMIT = 200;
    static final int SECURITY_LOG_DEFAULT = 100;
    static final int SECURITY_LOG_MAX = 500;

    private static final String ADMIN_ATTRIBUTE = "brainfeed.admin";
    private static final String ADMINS_ONLY = "Admins only.";
    private static final String USER_NOT_FOUND = "User not found.";

    // The list filters' 400 messages. The admin page only ever sends allowed values, so these are
    // for hand-made URLs.
    static final String BAD_USER_STATUS = "Status must be all, active, banned or admin.";
    static final String BAD_READING_STATUS = "Status must be all, shown, hidden, refresh or missing.";
    static final String BAD_READING_SOURCE = "Source must be all, wikipedia, wikibooks, wikiversity or arxiv.";
    static final String BAD_ACTION = "Unknown action.";
    static final String BAD_TOPIC = "Topic must be a topic id (a whole number from 1 up).";
    static final String PICK_A_SOURCE = "Say which source's picture to hide (?source=wikipedia, wikibooks or wikiversity).";
    // Hiding a picture or allowing it again is a click per picture, so this only stops a script
    // (or a stolen admin session) from churning the block list. Counted per admin and per IP.
    static final int PICTURE_CHANGES_PER_ADMIN_PER_MINUTE = 30;
    static final int PICTURE_CHANGES_PER_IP_PER_MINUTE = 60;
    // ?action=all is the same as leaving it out, so the page's "All actions" choice can send it.
    private static final String ALL = "all";

    // Numbers in URLs are plain ASCII digits. Java's parseInt also takes "+5" and digits from other
    // scripts like "٥", which no link of ours ever has. The length cap keeps a huge number from
    // being parsed at all.
    private static final Pattern DIGITS = Pattern.compile("^[0-9]{1,18}$");
    private static final Pattern ALL_DIGITS = Pattern.compile("^[0-9]+$");

    /** The 403 for an admin without two-step verification. The admin page matches this text. */
    public static final String TWO_STEP_REQUIRED =
            "Turn on two-step verification on the Account page to use the admin tools.";

    /** JSON body of the admin endpoints that take a { reason }. Unknown fields are refused (see App). */
    record BanRequest(String reason) {
    }

    private final AdminRepository admins;
    private final AuthController auth;
    private final RequestLimit pictureLimit = RequestLimit.perIpAndUser("admin_picture_rate_limited",
            PICTURE_CHANGES_PER_IP_PER_MINUTE, PICTURE_CHANGES_PER_ADMIN_PER_MINUTE, FeedController.SLOW_DOWN_CHANGES);
    // The security log file (logins, failed logins, bans...); null when there isn't one, e.g. in tests.
    private final SecurityLogFile securityLog;

    /** Without a security log file, so GET /api/admin/security-log returns no events (used in tests). */
    public AdminController(AdminRepository admins, AuthController auth) {
        this(admins, auth, null);
    }

    /** Wired up in App, with the same security log file SecurityLog writes to. */
    public AdminController(AdminRepository admins, AuthController auth, SecurityLogFile securityLog) {
        this.admins = admins;
        this.auth = auth;
        this.securityLog = securityLog;
    }

    /** Adds the admin routes, with the admin check in front of all of /api/admin/*. */
    public void register(RoutesConfig routes) {
        routes.before("/api/admin/*", this::requireAdmin);
        routes.get("/api/admin/stats", this::handleStats);
        routes.get("/api/admin/users", this::handleSearchUsers);
        routes.put("/api/admin/users/{id}/ban", this::handleBanUser);
        routes.delete("/api/admin/users/{id}/ban", this::handleUnbanUser);
        routes.get("/api/admin/videos", this::handleSearchVideos);
        routes.get("/api/admin/banned-videos", this::handleBannedVideos);
        routes.put("/api/admin/banned-videos/{youtubeId}", this::handleBanVideo);
        routes.delete("/api/admin/banned-videos/{youtubeId}", this::handleUnbanVideo);
        routes.get("/api/admin/actions", this::handleActions);
        routes.get("/api/admin/security-log", this::handleSecurityLog);
        routes.get("/api/admin/topics", this::handleAiTopics);
        routes.delete("/api/admin/topics/{id}", this::handleRemoveTopic);
        routes.post("/api/admin/topics/{id}/approve", this::handleApproveTopic);
        routes.get("/api/admin/quiz-reports", this::handleQuizReports);
        routes.post("/api/admin/quiz-reports/{youtubeId}/rewrite", this::handleRewriteQuiz);
        routes.delete("/api/admin/quiz-reports/{youtubeId}", this::handleDismissQuizReports);
        routes.get("/api/admin/readings", this::handleReadings);
        routes.post("/api/admin/readings/{topicId}/refresh", this::handleRefreshReading);
        routes.put("/api/admin/readings/{topicId}/hidden", this::handleHideReading);
        routes.delete("/api/admin/readings/{topicId}/hidden", this::handleUnhideReading);
        routes.put("/api/admin/readings/{topicId}/picture-hidden", this::handleHidePicture);
        routes.get("/api/admin/blocked-pictures", this::handleBlockedPictures);
        routes.delete("/api/admin/blocked-pictures/{id}", this::handleAllowPicture);
    }

    /** The before-handler: runs {@link #checkAccess} and keeps the admin for the route. */
    private void requireAdmin(Context ctx) {
        ctx.attribute(ADMIN_ATTRIBUTE, checkAccess(ctx));
    }

    /**
     * 401 if not logged in, 403 if logged in but not an admin, or an admin without two-step
     * verification. Refusals of signed-in users are security-logged. Public so ExportController
     * applies the exact same rule.
     */
    public User checkAccess(Context ctx) {
        Optional<User> user = auth.currentUser(ctx);
        User admin;
        try {
            admin = checkAdmin(user);
        } catch (ApiException e) {
            if (e.status() == 403) {
                SecurityLog.failure("admin_access", ctx, user.get().id(), "not an admin");
            }
            throw e;
        }
        if (!auth.twoStepOn(admin.id())) {
            SecurityLog.failure("admin_access", ctx, admin.id(), "two-step verification off");
            throw ApiException.forbidden(TWO_STEP_REQUIRED);
        }
        return admin;
    }

    /** The access rule on its own, so it can be unit tested: 401 for guests, 403 for non-admins. */
    static User checkAdmin(Optional<User> user) {
        User found = user.orElseThrow(ApiException::notLoggedIn);
        if (!found.admin()) {
            throw ApiException.forbidden(ADMINS_ONLY);
        }
        return found;
    }

    /** The admin that requireAdmin let through. Refuses if it somehow didn't run. */
    private static User admin(Context ctx) {
        User user = ctx.attribute(ADMIN_ATTRIBUTE);
        if (user == null || !user.admin()) {
            throw ApiException.forbidden(ADMINS_ONLY);
        }
        return user;
    }

    /** GET /api/admin/stats: user, admin and video counts for the admin overview. */
    private void handleStats(Context ctx) {
        admin(ctx);
        ctx.json(admins.stats());
    }

    /**
     * GET /api/admin/users?q=text&status=all|active|banned|admin — matches username, email or IP
     * address; no q lists the newest users. The status filter runs in the database, so it isn't
     * only applied to the 50 rows the page gets.
     */
    private void handleSearchUsers(Context ctx) {
        admin(ctx);
        AdminRepository.UserStatus status = parseChoice(ctx.queryParam("status"),
                AdminRepository.UserStatus.class, AdminRepository.UserStatus.ALL, BAD_USER_STATUS);
        ctx.json(Map.of("users", admins.searchUsers(likePattern(ctx.queryParam("q")), status, SEARCH_LIMIT)));
    }

    /**
     * PUT /api/admin/users/{id}/ban with { reason }: bans the user and logs them out everywhere.
     * 400 for yourself or another admin (see {@link #checkCanBan}).
     */
    private void handleBanUser(Context ctx) {
        User admin = admin(ctx);
        long userId = parseUserId(ctx.pathParam("id"));
        String reason = checkReason(RequestBodies.parse(ctx, BanRequest.class).reason());
        AdminRepository.AdminUser target = admins.findUser(userId)
                .orElseThrow(() -> ApiException.notFound(USER_NOT_FOUND));
        checkCanBan(admin, target);
        if (!admins.banUser(admin.id(), ctx.ip(), userId, reason)) {
            throw ApiException.notFound(USER_NOT_FOUND);
        }
        SecurityLog.success("admin_ban_user", ctx, admin.id(), "target=" + userId);
        ctx.status(204);
    }

    /** DELETE /api/admin/users/{id}/ban: lifts a ban. 404 if they weren't banned. */
    private void handleUnbanUser(Context ctx) {
        User admin = admin(ctx);
        long userId = parseUserId(ctx.pathParam("id"));
        if (!admins.unbanUser(admin.id(), ctx.ip(), userId)) {
            throw ApiException.notFound("That user isn't banned.");
        }
        SecurityLog.success("admin_unban_user", ctx, admin.id(), "target=" + userId);
        ctx.status(204);
    }

    /**
     * GET /api/admin/videos?q=words&topic=id — videos in the feed by title, channel or id. A topic
     * narrows it to that topic, and a subject to its sub-topics too.
     */
    private void handleSearchVideos(Context ctx) {
        admin(ctx);
        Integer topicId = parseTopicFilter(ctx.queryParam("topic"));
        ctx.json(Map.of("videos", admins.searchVideos(likePattern(ctx.queryParam("q")), topicId, SEARCH_LIMIT)));
    }

    /** GET /api/admin/banned-videos: the newest video bans, with who banned each and why. */
    private void handleBannedVideos(Context ctx) {
        admin(ctx);
        ctx.json(Map.of("videos", admins.bannedVideos(LIST_LIMIT)));
    }

    /**
     * PUT /api/admin/banned-videos/{youtubeId} with { reason }: removes the video from the feed for
     * good. Works for ids we haven't fetched yet, so a bad video can be blocked before it shows up.
     */
    private void handleBanVideo(Context ctx) {
        User admin = admin(ctx);
        String youtubeId = FeedController.checkYoutubeId(ctx.pathParam("youtubeId"));
        String reason = checkReason(RequestBodies.parse(ctx, BanRequest.class).reason());
        admins.banVideo(admin.id(), ctx.ip(), youtubeId, reason);
        SecurityLog.success("admin_ban_video", ctx, admin.id(), "target=" + youtubeId);
        ctx.status(204);
    }

    /** DELETE /api/admin/banned-videos/{youtubeId}: lifts the ban; the video returns on its next refresh. */
    private void handleUnbanVideo(Context ctx) {
        User admin = admin(ctx);
        String youtubeId = FeedController.checkYoutubeId(ctx.pathParam("youtubeId"));
        if (!admins.unbanVideo(admin.id(), ctx.ip(), youtubeId)) {
            throw ApiException.notFound("That video isn't banned.");
        }
        SecurityLog.success("admin_unban_video", ctx, admin.id(), "target=" + youtubeId);
        ctx.status(204);
    }

    /**
     * GET /api/admin/topics: AI-added topics, the ones waiting for the review or held by it first,
     * with who added them, how many picked them and whether everyone can see them.
     */
    private void handleAiTopics(Context ctx) {
        admin(ctx);
        ctx.json(Map.of("topics", admins.aiTopics(LIST_LIMIT)));
    }

    /** DELETE /api/admin/topics/{id} with { reason }: removes an AI-added topic and blocks its name. */
    private void handleRemoveTopic(Context ctx) {
        User admin = admin(ctx);
        int topicId = parseTopicId(ctx.pathParam("id"));
        String reason = checkReason(RequestBodies.parse(ctx, BanRequest.class).reason());
        if (!admins.removeAiTopic(admin.id(), ctx.ip(), topicId, reason)) {
            throw ApiException.notFound("No AI-added topic with that id. Seeded topics can't be removed here.");
        }
        SecurityLog.success("admin_remove_topic", ctx, admin.id(), "target=" + topicId);
        ctx.status(204);
    }

    /**
     * POST /api/admin/topics/{id}/approve: lets everyone see a typed topic the AI review held back
     * (or hasn't reviewed yet, e.g. while Ollama is down). No body.
     */
    private void handleApproveTopic(Context ctx) {
        User admin = admin(ctx);
        int topicId = parseTopicId(ctx.pathParam("id"));
        if (!admins.approveAiTopic(admin.id(), ctx.ip(), topicId)) {
            throw ApiException.notFound("No AI-added topic with that id is waiting for approval.");
        }
        SecurityLog.success("admin_approve_topic", ctx, admin.id(), "target=" + topicId);
        ctx.status(204);
    }

    /** GET /api/admin/quiz-reports: reported quizzes, most reported first, with their answers. */
    private void handleQuizReports(Context ctx) {
        admin(ctx);
        ctx.json(Map.of("quizzes", admins.quizReports(SEARCH_LIMIT)));
    }

    /**
     * POST /api/admin/quiz-reports/{youtubeId}/rewrite with { reason }: deletes the summary and quiz
     * (and so its reports), so it's written again the next time someone opens the video. Points
     * already earned stay (see AdminRepository.rewriteQuiz).
     */
    private void handleRewriteQuiz(Context ctx) {
        User admin = admin(ctx);
        String youtubeId = FeedController.checkYoutubeId(ctx.pathParam("youtubeId"));
        String reason = checkReason(RequestBodies.parse(ctx, BanRequest.class).reason());
        if (!admins.rewriteQuiz(admin.id(), ctx.ip(), youtubeId, reason)) {
            throw ApiException.notFound("That video has no quiz.");
        }
        SecurityLog.success("admin_rewrite_quiz", ctx, admin.id(), "target=" + youtubeId);
        ctx.status(204);
    }

    /** DELETE /api/admin/quiz-reports/{youtubeId} with { reason }: clears the reports, keeps the quiz. */
    private void handleDismissQuizReports(Context ctx) {
        User admin = admin(ctx);
        String youtubeId = FeedController.checkYoutubeId(ctx.pathParam("youtubeId"));
        String reason = checkReason(RequestBodies.parse(ctx, BanRequest.class).reason());
        if (!admins.dismissQuizReports(admin.id(), ctx.ip(), youtubeId, reason)) {
            throw ApiException.notFound("That video has no reports.");
        }
        SecurityLog.success("admin_dismiss_quiz_reports", ctx, admin.id(), "target=" + youtubeId);
        ctx.status(204);
    }

    /**
     * GET /api/admin/readings?q=name&status=all|shown|hidden|refresh|missing&source=all|wikipedia|...
     * — Quick reads by topic name, one row per topic and source. status=missing also lists topics
     * a source never looked up.
     */
    private void handleReadings(Context ctx) {
        admin(ctx);
        AdminRepository.ReadingStatus status = parseChoice(ctx.queryParam("status"),
                AdminRepository.ReadingStatus.class, AdminRepository.ReadingStatus.ALL, BAD_READING_STATUS);
        Source source = parseSource(ctx.queryParam("source"));
        ctx.json(Map.of("readings", admins.readings(likePattern(ctx.queryParam("q")), status, source, SEARCH_LIMIT)));
    }

    /**
     * POST /api/admin/readings/{topicId}/refresh[?source=wikibooks]: ReadingRefresher looks it up
     * again on its next run, from that source or (without ?source) from every source. Never
     * fetched from here, so this can't be used to send a source a flood of requests.
     */
    private void handleRefreshReading(Context ctx) {
        User admin = admin(ctx);
        int topicId = parseTopicId(ctx.pathParam("topicId"));
        Source source = parseSource(ctx.queryParam("source"));
        if (!admins.refreshReading(admin.id(), ctx.ip(), topicId, source)) {
            throw ApiException.notFound("That topic has no Quick read yet. It will be looked up on its own.");
        }
        SecurityLog.success("admin_refresh_reading", ctx, admin.id(), "target=" + topicId + sourceLog(source));
        ctx.status(204);
    }

    /**
     * PUT /api/admin/readings/{topicId}/hidden[?source=wikibooks] with { reason }: stops showing
     * that source's Quick read, or (without ?source) every Quick read of the topic, until unhidden.
     */
    private void handleHideReading(Context ctx) {
        User admin = admin(ctx);
        int topicId = parseTopicId(ctx.pathParam("topicId"));
        Source source = parseSource(ctx.queryParam("source"));
        String reason = checkReason(RequestBodies.parse(ctx, BanRequest.class).reason());
        if (!admins.hideReading(admin.id(), ctx.ip(), topicId, source, reason)) {
            throw ApiException.notFound(source == null ? "Topic not found." : "That topic has no Quick read from that source yet.");
        }
        SecurityLog.success("admin_hide_reading", ctx, admin.id(), "target=" + topicId + sourceLog(source));
        ctx.status(204);
    }

    /**
     * DELETE /api/admin/readings/{topicId}/hidden[?source=wikibooks]: shows the Quick read again
     * (that source's, or without ?source the whole topic's). 404 if it wasn't hidden that way.
     */
    private void handleUnhideReading(Context ctx) {
        User admin = admin(ctx);
        int topicId = parseTopicId(ctx.pathParam("topicId"));
        Source source = parseSource(ctx.queryParam("source"));
        if (!admins.unhideReading(admin.id(), ctx.ip(), topicId, source)) {
            throw ApiException.notFound("That Quick read isn't hidden.");
        }
        SecurityLog.success("admin_unhide_reading", ctx, admin.id(), "target=" + topicId + sourceLog(source));
        ctx.status(204);
    }

    /**
     * PUT /api/admin/readings/{topicId}/picture-hidden?source=wikipedia with { reason }: takes the
     * Commons picture off that reading (and any other showing the same file) and blocks the file
     * name, so refreshes can't bring it back. The source is required: a picture belongs to one
     * source's reading. 404 when that reading has no picture.
     */
    private void handleHidePicture(Context ctx) {
        User admin = admin(ctx);
        pictureLimit.checkUser(ctx, pictureLimit.checkIp(ctx), admin.id());
        int topicId = parseTopicId(ctx.pathParam("topicId"));
        Source source = parseSource(ctx.queryParam("source"));
        if (source == null) {
            throw ApiException.badRequest(PICK_A_SOURCE);
        }
        String reason = checkReason(RequestBodies.parse(ctx, BanRequest.class).reason());
        if (!admins.hidePicture(admin.id(), ctx.ip(), topicId, source, reason)) {
            throw ApiException.notFound("That Quick read has no picture.");
        }
        // the file name came from Commons, so only our own ids go in the security log
        SecurityLog.success("admin_hide_picture", ctx, admin.id(), "target=" + topicId + sourceLog(source));
        ctx.status(204);
    }

    /** GET /api/admin/blocked-pictures: the hidden Commons files, newest first (at most 200). */
    private void handleBlockedPictures(Context ctx) {
        admin(ctx);
        ctx.json(Map.of("pictures", admins.blockedPictures(LIST_LIMIT)));
    }

    /**
     * DELETE /api/admin/blocked-pictures/{id}: lets that Commons file be shown again. Readings get
     * it back on their next lookup. 404 if it isn't blocked.
     */
    private void handleAllowPicture(Context ctx) {
        User admin = admin(ctx);
        pictureLimit.checkUser(ctx, pictureLimit.checkIp(ctx), admin.id());
        long id = parseId(ctx.pathParam("id"), Long.MAX_VALUE, "Invalid picture id.");
        if (!admins.allowPicture(admin.id(), ctx.ip(), id)) {
            throw ApiException.notFound("That picture isn't hidden.");
        }
        SecurityLog.success("admin_allow_picture", ctx, admin.id(), "target=" + id);
        ctx.status(204);
    }

    /** The ?source= filter: one of the Source ids, or null for all (missing, blank or "all"). */
    static Source parseSource(String value) {
        if (value == null || value.isBlank() || value.equals(ALL)) {
            return null;
        }
        return parseChoice(value, Source.class, null, BAD_READING_SOURCE);
    }

    // only ever a fixed id from the Source enum, so it's safe in the security log
    private static String sourceLog(Source source) {
        return source == null ? "" : " source=" + source.id();
    }

    /**
     * GET /api/admin/actions?action=name&q=text — the 50 newest admin actions of that kind (all
     * kinds when missing or "all") whose admin, target or reason matches, with the admin's IP.
     */
    private void handleActions(Context ctx) {
        admin(ctx);
        String action = parseAction(ctx.queryParam("action"));
        ctx.json(Map.of("actions", admins.recentActions(action, likePattern(ctx.queryParam("q")), SEARCH_LIMIT)));
    }

    /**
     * GET /api/admin/security-log?limit=100 — the newest entries of the security log file
     * (logins, failed logins, admin actions, denied admin access), newest first.
     */
    private void handleSecurityLog(Context ctx) {
        admin(ctx);
        int limit = parseLimit(ctx.queryParam("limit"));
        ctx.json(Map.of("events", securityLog == null ? List.of() : securityLog.readRecent(limit)));
    }

    /**
     * A filter value that must be one of {@code type}'s values, written in lower case ("banned"
     * for BANNED). Missing or blank means {@code fallback}; anything else is a 400 with {@code message}.
     */
    static <E extends Enum<E>> E parseChoice(String value, Class<E> type, E fallback, String message) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        for (E choice : type.getEnumConstants()) {
            if (choice.name().toLowerCase(Locale.ROOT).equals(value)) {
                return choice;
            }
        }
        throw ApiException.badRequest(message);
    }

    /** The ?action= filter: one of AdminRepository.ACTIONS, or null for all of them. */
    static String parseAction(String value) {
        if (value == null || value.isBlank() || value.equals(ALL)) {
            return null;
        }
        if (!AdminRepository.ACTIONS.contains(value)) {
            throw ApiException.badRequest(BAD_ACTION);
        }
        return value;
    }

    /**
     * The ?topic= filter: a topic id that fits a Postgres integer, or null when missing or blank.
     * An id with no topic is allowed and just finds nothing, like any other search.
     */
    static Integer parseTopicFilter(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        Long id = NumberInput.parse(value);
        if (id == null || id < 1 || id > Integer.MAX_VALUE) {
            throw ApiException.badRequest(BAD_TOPIC);
        }
        return id.intValue();
    }

    /**
     * The ?limit= value: 100 when missing, and a whole number from 1 up. Anything above 500 (even
     * one too long to fit in a number) means 500, the most the page shows.
     */
    static int parseLimit(String value) {
        if (value == null || value.isBlank()) {
            return SECURITY_LOG_DEFAULT;
        }
        String trimmed = value.trim();
        // Leading zeros don't change the value; without them, only "0" itself is left empty.
        String significant = trimmed.replaceFirst("^0+", "");
        if (!ALL_DIGITS.matcher(trimmed).matches() || significant.isEmpty()) {
            throw ApiException.badRequest("limit must be a whole number from 1 to " + SECURITY_LOG_MAX + ".");
        }
        if (!DIGITS.matcher(significant).matches()) {
            return SECURITY_LOG_MAX;
        }
        return (int) Math.min(Long.parseLong(significant), SECURITY_LOG_MAX);
    }

    /**
     * Admins can't ban themselves (they'd lock themselves out) or other admins (so one admin
     * can't lock out the rest). To ban an admin, remove their admin access in the database first.
     */
    static void checkCanBan(User admin, AdminRepository.AdminUser target) {
        if (target.id() == admin.id()) {
            throw ApiException.badRequest("You can't ban your own account.");
        }
        if (target.admin()) {
            throw ApiException.badRequest("Admins can't be banned. Remove their admin access first.");
        }
    }

    /** A ban reason is required, so the log always says why. Control characters are refused. */
    public static String checkReason(String reason) {
        String trimmed = reason == null ? "" : reason.strip();
        if (trimmed.isEmpty()) {
            throw ApiException.badRequest("Please give a reason.");
        }
        if (trimmed.length() > MAX_REASON || trimmed.chars().anyMatch(AdminController::breaksTheLine)) {
            throw ApiException.badRequest("Reason must be at most " + MAX_REASON + " characters on one line.");
        }
        return trimmed;
    }

    // Control characters, plus U+2028 and U+2029, which aren't control characters but still start
    // a new line on the admin page and in the CSV export.
    private static boolean breaksTheLine(int c) {
        return Character.isISOControl(c) || c == ' ' || c == ' ';
    }

    /** A topic id from the URL: a positive whole number that fits a Postgres integer, or a 400. */
    static int parseTopicId(String id) {
        return (int) parseId(id, Integer.MAX_VALUE, "Invalid topic id.");
    }

    /** A user id from the URL: a positive whole number, or a 400. */
    static long parseUserId(String id) {
        return parseId(id, Long.MAX_VALUE, "Invalid user id.");
    }

    /**
     * Plain digits from 1 to {@code max}, or a 400 with {@code message}. Letters, signs, decimals,
     * spaces and numbers too big to be an id all get the same plain message, never a 500.
     */
    private static long parseId(String id, long max, String message) {
        if (id != null && DIGITS.matcher(id).matches()) {
            long value = Long.parseLong(id);
            if (value >= 1 && value <= max) {
                return value;
            }
        }
        throw ApiException.badRequest(message);
    }

    /**
     * Turns a search box value into an ILIKE pattern that matches it anywhere. %, _ and \ are
     * escaped so they're searched for literally instead of acting as wildcards.
     */
    public static String likePattern(String search) {
        String trimmed = search == null ? "" : search.strip();
        if (trimmed.length() > MAX_SEARCH) {
            throw ApiException.badRequest("Search is too long.");
        }
        String escaped = trimmed.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
        return "%" + escaped + "%";
    }
}
