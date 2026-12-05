package edu.cpsc488.brainfeed.flashcards;

import edu.cpsc488.brainfeed.ApiException;
import edu.cpsc488.brainfeed.RequestBodies;
import edu.cpsc488.brainfeed.admin.AdminController;
import edu.cpsc488.brainfeed.auth.SecurityLog;
import edu.cpsc488.brainfeed.auth.User;
import edu.cpsc488.brainfeed.feed.NumberInput;
import io.javalin.config.RoutesConfig;
import io.javalin.http.Context;

import java.util.Map;
import java.util.function.Function;

/**
 * The admin page's Flashcards tab, for a set the model got wrong:
 * <ul>
 *   <li>GET /api/admin/flashcards?q=title: the newest sets with their cards</li>
 *   <li>POST /api/admin/flashcards/{setId}/rewrite with { reason }: deletes the set so it's written
 *       again the next time someone opens its video or reading, like rewriting a reported quiz</li>
 * </ul>
 * Under /api/admin/, so AdminController's before-handler already refuses non-admins and admins
 * without two-step verification; each handler runs the same check again (like ExportController),
 * so moving a route can't open it up.
 */
public class FlashcardAdminController {

    // Same page size as the admin page's other lists (AdminController.SEARCH_LIMIT).
    static final int LIST_LIMIT = 50;

    /** The { reason } body. Unknown fields are refused (see App.jsonMapper). */
    record RewriteRequest(String reason) {
    }

    private final FlashcardRepository sets;
    // AdminController.checkAccess: the signed-in admin, or a 401/403
    private final Function<Context, User> checkAdmin;

    /** Wired up in App, with the admin page's access rule. */
    public FlashcardAdminController(FlashcardRepository sets, AdminController adminAccess) {
        this(sets, adminAccess::checkAccess);
    }

    /** For tests: a stand-in for the access check. */
    FlashcardAdminController(FlashcardRepository sets, Function<Context, User> checkAdmin) {
        this.sets = sets;
        this.checkAdmin = checkAdmin;
    }

    /** Adds the two admin routes. */
    public void register(RoutesConfig routes) {
        routes.get("/api/admin/flashcards", this::handleList);
        routes.post("/api/admin/flashcards/{setId}/rewrite", this::handleRewrite);
    }

    /** GET /api/admin/flashcards?q=: the newest sets whose title matches. */
    private void handleList(Context ctx) {
        checkAdmin.apply(ctx);
        ctx.json(Map.of("sets", sets.adminList(AdminController.likePattern(ctx.queryParam("q")), LIST_LIMIT)));
    }

    /** POST /api/admin/flashcards/{setId}/rewrite: deletes the set and logs it. 204, or 404. */
    private void handleRewrite(Context ctx) {
        User admin = checkAdmin.apply(ctx);
        long setId = parseSetId(ctx.pathParam("setId"));
        String reason = AdminController.checkReason(RequestBodies.parse(ctx, RewriteRequest.class).reason());
        if (!sets.rewrite(admin.id(), ctx.ip(), setId, reason)) {
            throw ApiException.notFound("That flashcard set doesn't exist.");
        }
        // Only the set's id goes in the security log: its title came from YouTube or Wikipedia.
        SecurityLog.success("admin_rewrite_flashcards", ctx, admin.id(), "target=" + setId);
        ctx.status(204);
    }

    /** A set id from the URL: plain digits, at least 1, or a 400. */
    static long parseSetId(String text) {
        Long id = NumberInput.parse(text);
        if (id == null || id < 1 || !text.equals(text.strip())) {
            throw ApiException.badRequest("Invalid flashcard set id.");
        }
        return id;
    }
}
