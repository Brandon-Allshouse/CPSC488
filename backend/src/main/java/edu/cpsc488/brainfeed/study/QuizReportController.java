package edu.cpsc488.brainfeed.study;

import edu.cpsc488.brainfeed.ApiException;
import edu.cpsc488.brainfeed.ClientIp;
import edu.cpsc488.brainfeed.RequestBodies;
import edu.cpsc488.brainfeed.auth.AuthController;
import edu.cpsc488.brainfeed.auth.LoginRateLimiter;
import edu.cpsc488.brainfeed.auth.SecurityLog;
import edu.cpsc488.brainfeed.auth.User;
import edu.cpsc488.brainfeed.llm.UntrustedText;
import io.javalin.config.RoutesConfig;
import io.javalin.http.Context;

import java.text.Normalizer;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * PUT /api/me/quiz-reports/{youtubeId}: a signed-in user says a video's AI summary or quiz is
 * wrong (SECURITY.md gap 14). Admins see the most reported ones on the admin page and can have
 * the quiz rewritten or dismiss the reports (AdminController).
 *
 * <p>Only signed-in users can report, so every report has an account behind it, and each account
 * has one report per video (reporting again replaces it). The user always comes from the session.
 */
public class QuizReportController {

    /** Same list as quiz_reports.reason in R__schema.sql and REPORT_REASONS in api/study.ts. */
    static final Set<String> REASONS = Set.of("wrong_answer", "confusing", "not_about_video", "other");
    /** Same as quiz_reports.details in R__schema.sql and the box in StudyBox. */
    static final int MAX_DETAILS = 200;
    // Nobody reports more than a few quizzes an hour by hand. These stop a script from flooding
    // the admin list; the IP limit is higher because a class on one network shares an IP.
    static final int PER_USER_PER_HOUR = 20;
    static final int PER_IP_PER_HOUR = 60;

    private static final Pattern YOUTUBE_ID = Pattern.compile("^[A-Za-z0-9_-]{11}$");
    // Zero-width and other invisible format characters, which could hide text from the admin.
    private static final Pattern INVISIBLE = Pattern.compile("\\p{Cf}");

    /** {"reason": "wrong_answer", "details": "optional words"}. Unknown fields are refused. */
    record ReportRequest(String reason, String details) {
    }

    private final QuizReportRepository reports;
    private final AuthController auth;
    private final LoginRateLimiter perUser = new LoginRateLimiter(PER_USER_PER_HOUR, Duration.ofHours(1));
    private final LoginRateLimiter perIp = new LoginRateLimiter(PER_IP_PER_HOUR, Duration.ofHours(1));

    /** Wired up in App. */
    public QuizReportController(QuizReportRepository reports, AuthController auth) {
        this.reports = reports;
        this.auth = auth;
    }

    /** Adds PUT /api/me/quiz-reports/{youtubeId}. */
    public void register(RoutesConfig routes) {
        routes.put("/api/me/quiz-reports/{youtubeId}", this::handleReport);
    }

    /** PUT /api/me/quiz-reports/{youtubeId}: saves or replaces the user's report. Returns {updated}. */
    private void handleReport(Context ctx) {
        User user = auth.currentUser(ctx).orElseThrow(() -> ApiException.unauthorized("Not logged in."));
        limit(ctx, user);

        String youtubeId = ctx.pathParam("youtubeId");
        if (!YOUTUBE_ID.matcher(youtubeId).matches()) {
            throw ApiException.badRequest("Invalid video id.");
        }
        ReportRequest request = RequestBodies.parse(ctx, ReportRequest.class);
        String reason = checkReason(request.reason());
        String details = cleanDetails(request.details());

        boolean updated = reports.report(user.id(), youtubeId, reason, details)
                .orElseThrow(() -> ApiException.notFound("This video has no quiz to report."));
        SecurityLog.success("quiz_report", ctx, user.id(), "video=" + youtubeId);
        ctx.json(Map.of("updated", updated));
    }

    // Counted before the input is checked, so a flood of bad requests is limited too. Checked and
    // counted in one step; a report refused by the account limit gives the IP its count back.
    private void limit(Context ctx, User user) {
        String ipKey = "ip:" + ClientIp.limitKey(ctx.ip());
        boolean allowed = perIp.tryRecord(ipKey);
        if (allowed && !perUser.tryRecord("user:" + user.id())) {
            perIp.undoLast(ipKey);
            allowed = false;
        }
        if (!allowed) {
            SecurityLog.failure("quiz_report_rate_limited", ctx, user.id(), "too many quiz reports");
            throw ApiException.tooManyRequests("You've sent a lot of reports. Try again in an hour.");
        }
    }

    /** One of {@link #REASONS}, otherwise a 400. */
    static String checkReason(String reason) {
        if (reason == null || !REASONS.contains(reason)) {
            throw ApiException.badRequest("Pick what's wrong with it.");
        }
        return reason;
    }

    /**
     * The optional free text, cleaned the way typed topic names are: look-alike characters
     * normalized, invisible ones removed, and line breaks and other control characters turned into
     * spaces, so it shows on one line for the admin. Blank becomes null. Too long is a 400 rather
     * than cut, so the admin never reads half a sentence.
     */
    static String cleanDetails(String details) {
        if (details == null) {
            return null;
        }
        String text = Normalizer.normalize(details, Normalizer.Form.NFKC);
        text = UntrustedText.oneLine(INVISIBLE.matcher(text).replaceAll(""));
        if (text.isEmpty()) {
            return null;
        }
        if (text.length() > MAX_DETAILS) {
            throw ApiException.badRequest("Keep it to " + MAX_DETAILS + " characters.");
        }
        return text;
    }
}
