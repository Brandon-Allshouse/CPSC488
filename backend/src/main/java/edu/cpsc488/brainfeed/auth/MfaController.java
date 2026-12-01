package edu.cpsc488.brainfeed.auth;

import edu.cpsc488.brainfeed.ApiException;
import edu.cpsc488.brainfeed.RequestBodies;
import io.javalin.config.RoutesConfig;
import io.javalin.http.Context;

import java.util.List;
import java.util.Map;

/**
 * Two-step verification on the Account page: status, setup, turning it off and new recovery
 * codes ({@code /api/me/mfa}). The code step of logging in is in {@link AuthController}.
 *
 * <p>Everything here needs a session. Starting setup needs the current password; turning it off
 * and new recovery codes need the password and a current code, so a stolen session alone can't
 * remove the second factor or read fresh recovery codes (OWASP ASVS 3.7.1). Turning it on signs
 * out every other device.
 */
public class MfaController {

    private static final String WRONG_CODE = "That code isn't right.";

    /** JSON body of POST /api/me/mfa/setup. Unknown fields are refused (see App). */
    record PasswordRequest(String password) {
    }

    /** JSON body of POST /api/me/mfa/enable. */
    record CodeRequest(String code) {
    }

    /** JSON body of POST /api/me/mfa/recovery-codes and DELETE /api/me/mfa. */
    record PasswordAndCodeRequest(String password, String code) {
    }

    private final AuthController auth;
    private final Mfa mfa;

    /** Wired up in App; {@code auth} finds the user and re-checks passwords. */
    public MfaController(AuthController auth, Mfa mfa) {
        this.auth = auth;
        this.mfa = mfa;
    }

    /** Adds the /api/me/mfa routes. */
    public void register(RoutesConfig routes) {
        routes.get("/api/me/mfa", this::handleStatus);
        routes.post("/api/me/mfa/setup", this::handleStartSetup);
        routes.post("/api/me/mfa/enable", this::handleEnable);
        routes.post("/api/me/mfa/recovery-codes", this::handleRegenerate);
        routes.delete("/api/me/mfa", this::handleDisable);
    }

    /** The logged-in user, or a 401. */
    private User requireUser(Context ctx) {
        return auth.currentUser(ctx).orElseThrow(() -> ApiException.unauthorized("Not logged in."));
    }

    /** GET /api/me/mfa: whether it's on and how many recovery codes are left (0 when off). */
    private void handleStatus(Context ctx) {
        User user = requireUser(ctx);
        boolean enabled = mfa.isEnabled(user.id());
        ctx.json(Map.of("enabled", enabled, "recoveryCodesLeft", enabled ? mfa.recoveryCodesLeft(user.id()) : 0));
    }

    /** Returns a new secret, its otpauth:// link and the QR code's rows. Nothing changes for login yet. */
    private void handleStartSetup(Context ctx) {
        User user = requireUser(ctx);
        PasswordRequest req = RequestBodies.parse(ctx, PasswordRequest.class);
        auth.requireCurrentPassword(ctx, user, req.password() == null ? "" : req.password(), "mfa_setup");
        Mfa.Setup setup = mfa.startSetup(user)
                .orElseThrow(() -> ApiException.conflict("Two-step verification is already on."));
        SecurityLog.success("mfa_setup_started", ctx, user.id());
        ctx.json(Map.of("secret", setup.secret(), "uri", setup.uri(),
                "qr", Map.of("size", setup.qr().size(), "rows", setup.qr())));
    }

    /**
     * The first code from the app turns it on. The recovery codes are in this response only. Every
     * other device is signed out, and this browser gets a new session cookie so it stays signed in.
     */
    private void handleEnable(Context ctx) {
        User user = requireUser(ctx);
        CodeRequest req = RequestBodies.parse(ctx, CodeRequest.class);
        List<String> codes = mfa.confirmSetup(ctx, user, req.code())
                .orElseThrow(() -> ApiException.forbidden(WRONG_CODE));
        auth.startNewSession(ctx, user);
        SecurityLog.success("mfa_enabled", ctx, user.id(), "other sessions ended");
        ctx.json(Map.of("recoveryCodes", codes));
    }

    /** POST /api/me/mfa/recovery-codes: 10 new recovery codes, shown once; the old ones stop working. */
    private void handleRegenerate(Context ctx) {
        User user = requireUser(ctx);
        PasswordAndCodeRequest req = RequestBodies.parse(ctx, PasswordAndCodeRequest.class);
        requirePasswordAndCode(ctx, user, req, "mfa_recovery_codes");
        List<String> codes = mfa.regenerateRecoveryCodes(user.id())
                .orElseThrow(() -> ApiException.conflict("Two-step verification is off."));
        SecurityLog.success("mfa_recovery_codes_replaced", ctx, user.id());
        ctx.json(Map.of("recoveryCodes", codes));
    }

    /** DELETE /api/me/mfa: turns two-step verification off and deletes the secret and recovery codes. */
    private void handleDisable(Context ctx) {
        User user = requireUser(ctx);
        PasswordAndCodeRequest req = RequestBodies.parse(ctx, PasswordAndCodeRequest.class);
        requirePasswordAndCode(ctx, user, req, "mfa_disable");
        mfa.disable(user.id());
        SecurityLog.success("mfa_disabled", ctx, user.id());
        ctx.status(204);
    }

    /** Password first, then the code, both with their own limits. Wrong ones are 403, not 401. */
    private void requirePasswordAndCode(Context ctx, User user, PasswordAndCodeRequest req, String event) {
        if (!mfa.isEnabled(user.id())) {
            throw ApiException.conflict("Two-step verification is off.");
        }
        auth.requireCurrentPassword(ctx, user, req.password() == null ? "" : req.password(), event);
        if (mfa.checkCode(ctx, user.id(), req.code(), event) == Mfa.CodeCheck.WRONG) {
            throw ApiException.forbidden(WRONG_CODE);
        }
    }
}
