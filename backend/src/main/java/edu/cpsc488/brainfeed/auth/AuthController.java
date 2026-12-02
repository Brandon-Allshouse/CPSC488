package edu.cpsc488.brainfeed.auth;

import edu.cpsc488.brainfeed.ApiException;
import edu.cpsc488.brainfeed.ClientIp;
import edu.cpsc488.brainfeed.RequestBodies;
import io.javalin.config.RoutesConfig;
import io.javalin.http.Context;

import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Account and login endpoints: register, login (and its two-step code step when the account has
 * an authenticator app, see {@link Mfa}), logout, "who am I" ({@code /api/auth/me}), and deleting
 * the account or changing its password or username. Request and response shapes are in
 * docs/api.md ("Auth API").
 *
 * <p>Other controllers should call {@link #currentUser(Context)} to find the logged-in user, and
 * not read the session cookie themselves.
 *
 * <p>Security-sensitive: read SECURITY.md before changing anything in this package.
 */
public class AuthController {

    // Input rules. These are mirrored by CHECK constraints in the database (R__schema.sql)
    // and by frontend/src/validation.ts; the backend is the source of truth.
    private static final int MAX_EMAIL = 254;
    private static final Pattern EMAIL = Pattern.compile("^[A-Za-z0-9._%+\\-]+@[A-Za-z0-9.\\-]+\\.[A-Za-z]{2,}$");
    static final int MIN_USERNAME = 3;
    static final int MAX_USERNAME = 30;
    private static final Pattern USERNAME =
            Pattern.compile("^[A-Za-z0-9_]{" + MIN_USERNAME + "," + MAX_USERNAME + "}$");
    // Shape of a token from SessionRepository.create: 43 base64url characters.
    private static final Pattern SESSION_TOKEN = Pattern.compile("^[A-Za-z0-9_-]{43}$");

    // Sign-up attempts allowed per IP in each window.
    static final int REGISTRATIONS_PER_WINDOW = 20;
    static final Duration REGISTRATION_WINDOW = Duration.ofHours(1);

    // Cookie names. With HTTPS they get the __Host- prefix (see the constructor).
    static final String SESSION_COOKIE = "brainfeed_session";
    static final String MFA_COOKIE = "brainfeed_mfa";
    private static final String HOST_PREFIX = "__Host-";

    // Deliberately doesn't say which part was wrong, so it can't be used to test whether an email
    // has an account.
    private static final String BAD_CREDENTIALS = "Incorrect email or password.";
    private static final String WRONG_PASSWORD = "That password isn't right.";
    private static final String WRONG_CODE = "That code isn't right.";
    private static final String USERNAME_RULES = "Username must be " + MIN_USERNAME + "-" + MAX_USERNAME
            + " characters: letters, numbers, or underscores.";

    // JSON request bodies. Jackson rejects bodies with any other fields (see App.java).
    record LoginRequest(String email, String password) {
    }

    /** JSON body of POST /api/auth/register. */
    record RegisterRequest(String email, String username, String password) {
    }

    /** JSON body of DELETE /api/me/account. {@code code} is only needed with two-step verification on. */
    record DeleteAccountRequest(String password, String code) {
    }

    /** JSON body of PUT /api/me/password. {@code code} is only needed with two-step verification on. */
    record ChangePasswordRequest(String currentPassword, String newPassword, String code) {
    }

    /** JSON body of PUT /api/me/username. */
    record ChangeUsernameRequest(String username, String password) {
    }

    /** JSON body of POST /api/auth/mfa: an authenticator app code or a recovery code. */
    record MfaLoginRequest(String code) {
    }

    private static final String MFA_LOGIN_EXPIRED = "Your sign-in timed out. Enter your email and password again.";

    private final UserRepository users;
    private final SessionRepository sessions;
    private final PasswordHasher hasher;
    private final PasswordPolicy policy;
    private final Mfa mfa;
    private final boolean secureCookies;
    // With HTTPS, the __Host- prefix makes the browser refuse the cookie unless it's Secure,
    // host-only and Path=/, so a subdomain can't overwrite it (OWASP Session Management).
    private final String cookieName;
    // Holds the pending-login token between a right password and the two-step code. Same
    // hardening as the session cookie, and it's useless on its own: it can only be swapped for a
    // session together with a right code.
    private final String mfaCookieName;
    // Verified when the email doesn't exist, so a failed login takes the same time whether or not
    // the account exists (prevents account enumeration by timing).
    private final String dummyHash;

    // Failed logins: 10 per IP, 10 per account from one IP, 100 per account overall, per 15 minutes.
    // See LoginThrottle for why the overall account limit is the loose one.
    private final LoginThrottle loginFailures = new LoginThrottle();
    private final LoginRateLimiter registrations =
            new LoginRateLimiter(REGISTRATIONS_PER_WINDOW, REGISTRATION_WINDOW);

    /**
     * Wired up in App. {@code secureCookies} (COOKIE_SECURE) adds the Secure flag and the __Host-
     * cookie names, for when the site is served over HTTPS.
     */
    public AuthController(UserRepository users, SessionRepository sessions, PasswordHasher hasher,
                          PasswordPolicy policy, Mfa mfa, boolean secureCookies) {
        this.users = users;
        this.sessions = sessions;
        this.hasher = hasher;
        this.policy = policy;
        this.mfa = mfa;
        this.secureCookies = secureCookies;
        this.cookieName = secureCookies ? HOST_PREFIX + SESSION_COOKIE : SESSION_COOKIE;
        this.mfaCookieName = secureCookies ? HOST_PREFIX + MFA_COOKIE : MFA_COOKIE;
        this.dummyHash = hasher.hash("dummy password used only for timing equalization");
    }

    /** Adds the /api/auth routes. */
    public void register(RoutesConfig routes) {
        routes.post("/api/auth/register", this::handleRegister);
        routes.post("/api/auth/login", this::handleLogin);
        routes.post("/api/auth/mfa", this::handleMfaLogin);
        routes.post("/api/auth/logout", this::handleLogout);
        routes.get("/api/auth/me", this::handleMe);
        routes.delete("/api/me/account", this::handleDeleteAccount);
        routes.put("/api/me/password", this::handleChangePassword);
        routes.put("/api/me/username", this::handleChangeUsername);
    }

    /**
     * POST /api/auth/register: creates the account and logs it in (201 with the user). The password
     * must pass {@link PasswordPolicy}; a taken email or username is a 409 from UserRepository.
     */
    private void handleRegister(Context ctx) {
        // Counted before validation on purpose: invalid attempts still cost us work (breach check,
        // hashing) and can still be used to probe which emails are taken. Checked and counted in
        // one step, so a burst of parallel sign-ups can't all get in before the first is counted.
        if (!registrations.tryRecord("ip:" + ClientIp.limitKey(ctx.ip()))) {
            SecurityLog.failure("register", ctx, null, "rate limited");
            throw ApiException.tooManyRequests("Too many sign-up attempts. Please try again later.");
        }

        RegisterRequest req = RequestBodies.parse(ctx, RegisterRequest.class);
        String email = normalizeEmail(req.email());
        String username = req.username() == null ? "" : req.username().trim();
        // Passwords are never trimmed or truncated (NIST SP 800-63B).
        String password = req.password() == null ? "" : req.password();

        if (!isValidEmail(email)) {
            throw ApiException.badRequest("Please enter a valid email address.");
        }
        if (!isValidUsername(username)) {
            throw ApiException.badRequest(USERNAME_RULES);
        }
        Optional<String> passwordProblem = policy.check(password, username, email);
        if (passwordProblem.isPresent()) {
            SecurityLog.failure("register", ctx, null, "password rejected by policy");
            throw ApiException.badRequest(passwordProblem.get());
        }

        User user = users.create(email, username, hasher.hash(password), ctx.ip());
        SecurityLog.success("register", ctx, user.id());
        startSession(ctx, user);
        ctx.status(201).json(Map.of("user", user));
    }

    /**
     * POST /api/auth/login: checks email and password and starts a session, or, with two-step
     * verification on, answers {@code {mfaRequired: true}} and sets the pending-login cookie instead.
     * Unknown emails and wrong passwords get the same message and take the same time.
     */
    private void handleLogin(Context ctx) {
        LoginRequest req = RequestBodies.parse(ctx, LoginRequest.class);
        String email = normalizeEmail(req.email());
        String password = req.password() == null ? "" : req.password();

        if (email.isEmpty() || password.isEmpty()) {
            throw ApiException.badRequest("Email and password are required.");
        }

        UserRepository.Credentials found = checkLogin(ctx, email, password);
        sessions.deleteExpired();

        User user = found.user();
        // Asked only now, after the right password, so the code step reveals nothing to someone
        // guessing passwords. No session yet: the browser gets a 5-minute pending-login cookie
        // that POST /api/auth/mfa swaps for one together with a right code.
        if (found.mfaEnabled()) {
            String pending = mfa.startLogin(user.id());
            setCookie(ctx, mfaCookieName, pending, Mfa.PENDING_LOGIN.toSeconds());
            SecurityLog.success("login_password", ctx, user.id(), "waiting for two-step code");
            ctx.json(Map.of("mfaRequired", true));
            return;
        }
        users.recordLogin(user.id(), ctx.ip());
        SecurityLog.success("login", ctx, user.id());
        startSession(ctx, user);
        ctx.json(Map.of("user", user));
    }

    /**
     * The password step of logging in: the failed-login limits, then the password, then the ban.
     * Returns the account when all three pass; otherwise throws the 401, 403 or 429 to send.
     */
    private UserRepository.Credentials checkLogin(Context ctx, String email, String password) {
        String ip = ctx.ip();
        if (loginFailures.isBlocked(ip, email)) {
            throw loginThrottled(ctx);
        }

        // Oversized input can't match a valid account; reject it without spending time hashing.
        if (email.length() > MAX_EMAIL || PasswordPolicy.length(password) > PasswordPolicy.MAX_LENGTH) {
            loginFailures.recordJunk(ip);
            SecurityLog.failure("login", ctx, null, "oversized input");
            throw ApiException.unauthorized(BAD_CREDENTIALS);
        }

        // Counted as a failure now, before hashing, so parallel requests can't all slip past the
        // limit; a right password takes it back below.
        if (!loginFailures.tryStart(ip, email)) {
            throw loginThrottled(ctx);
        }

        Optional<UserRepository.Credentials> found = users.findByEmail(email);
        String hash = found.map(UserRepository.Credentials::passwordHash).orElse(dummyHash);
        boolean passwordOk = hasher.verify(password, hash);

        if (found.isEmpty() || !passwordOk) {
            SecurityLog.failure("login", ctx, found.map(c -> c.user().id()).orElse(null),
                    found.isEmpty() ? "unknown account" : "wrong password");
            // Same message either way, so attackers can't tell which emails have accounts.
            throw ApiException.unauthorized(BAD_CREDENTIALS);
        }

        // Checked only after the password is right, so this can't be used to find out which
        // accounts are banned.
        if (found.get().banned()) {
            loginFailures.cancel(ip, email);
            SecurityLog.failure("login", ctx, found.get().user().id(), "account banned");
            throw ApiException.forbidden("This account has been suspended.");
        }

        loginFailures.succeeded(ip, email);
        return found.get();
    }

    /**
     * The second step of logging in with two-step verification on: an authenticator app code or a
     * recovery code, plus the pending-login cookie from a right password. A right code ends the
     * pending login (single use) and starts a real session. Five wrong codes end it too, so each
     * right password buys only a few guesses; Mfa also limits guesses per account and IP.
     */
    private void handleMfaLogin(Context ctx) {
        MfaLoginRequest req = RequestBodies.parse(ctx, MfaLoginRequest.class);
        String token = ctx.cookie(mfaCookieName);
        if (token == null || !SESSION_TOKEN.matcher(token).matches()) {
            throw ApiException.unauthorized(MFA_LOGIN_EXPIRED);
        }
        Optional<Long> userId = mfa.pendingLoginUser(token);
        // Banned (findById hides banned users) or deleted since the password step.
        Optional<User> user = userId.flatMap(users::findById);
        if (user.isEmpty()) {
            userId.ifPresent(id -> mfa.cancelLogin(token));
            clearCookie(ctx, mfaCookieName);
            throw ApiException.unauthorized(MFA_LOGIN_EXPIRED);
        }
        long id = user.get().id();

        if (mfa.checkCode(ctx, id, req.code(), "login_mfa") == Mfa.CodeCheck.WRONG) {
            if (!mfa.failLogin(token)) {
                clearCookie(ctx, mfaCookieName);
                throw ApiException.unauthorized("Too many wrong codes. Enter your email and password again.");
            }
            throw ApiException.unauthorized(WRONG_CODE);
        }
        if (!mfa.finishLogin(token)) {
            // another request with this pending login got there first, or it just expired
            clearCookie(ctx, mfaCookieName);
            throw ApiException.unauthorized(MFA_LOGIN_EXPIRED);
        }
        clearCookie(ctx, mfaCookieName);
        users.recordLogin(id, ctx.ip());
        SecurityLog.success("login", ctx, id, "with two-step code");
        startSession(ctx, user.get());
        ctx.json(Map.of("user", user.get()));
    }

    /** The 429 for a blocked login, logged as a security event. Returned so callers can {@code throw} it. */
    private ApiException loginThrottled(Context ctx) {
        SecurityLog.failure("login", ctx, null, "rate limited");
        return ApiException.tooManyRequests("Too many failed login attempts. Please try again in "
                + loginFailures.window().toMinutes() + " minutes.");
    }

    /** POST /api/auth/logout: ends this browser's session and clears the cookie. 204 even if logged out. */
    private void handleLogout(Context ctx) {
        Optional<User> user = currentUser(ctx);
        String token = ctx.cookie(cookieName);
        if (token != null) {
            sessions.delete(token);
        }
        user.ifPresent(u -> SecurityLog.success("logout", ctx, u.id()));
        clearCookie(ctx, cookieName);
        ctx.status(204);
    }

    /**
     * Deletes the signed-in user's account for good. The current password is required even with a
     * valid session (re-authentication, ASVS V3/V6), so someone who finds a logged-in laptop or
     * steals a cookie can't erase the account. Wrong passwords count against the same limits as
     * failed logins for this account and IP, so this endpoint gives no extra guesses. With two-step
     * verification on, a current code is needed too, so a known password alone isn't enough.
     */
    private void handleDeleteAccount(Context ctx) {
        User user = requireUser(ctx);
        DeleteAccountRequest req = RequestBodies.parse(ctx, DeleteAccountRequest.class);
        String password = req.password() == null ? "" : req.password();
        if (password.isEmpty()) {
            throw ApiException.badRequest("Enter your password to delete your account.");
        }

        requireCurrentPassword(ctx, user, password, "account_delete");
        requireCodeIfOn(ctx, user, req.code(), "account_delete");

        switch (users.delete(user.id())) {
            case LAST_ADMIN -> {
                SecurityLog.failure("account_delete", ctx, user.id(), "last admin");
                throw ApiException.conflict(
                        "You're the only admin. Make someone else an admin before deleting this account.");
            }
            case NOT_FOUND -> throw ApiException.notLoggedIn();
            // Only the id, which no longer points at anyone; never the email.
            case DELETED -> SecurityLog.success("account_deleted", ctx, user.id());
        }
        // The sessions went with the account (ON DELETE CASCADE); this clears the browser's copy.
        clearCookie(ctx, cookieName);
        ctx.status(204);
    }

    /**
     * Changes the signed-in user's password. Needs the current password (re-authentication, like
     * deleting the account), and the new one must pass the same rules as at sign-up (length,
     * not the email or username, not in a known breach). With two-step verification on, a current
     * code is needed too, checked last so a rejected new password doesn't use up the code.
     * Afterwards every session of the account is ended, on every device, and this browser gets a
     * brand-new one so it stays signed in.
     */
    private void handleChangePassword(Context ctx) {
        User user = requireUser(ctx);
        ChangePasswordRequest req = RequestBodies.parse(ctx, ChangePasswordRequest.class);
        // Passwords are never trimmed or truncated (NIST SP 800-63B).
        String currentPassword = req.currentPassword() == null ? "" : req.currentPassword();
        String newPassword = req.newPassword() == null ? "" : req.newPassword();
        if (newPassword.isEmpty()) {
            throw ApiException.badRequest("Enter a new password.");
        }

        requireCurrentPassword(ctx, user, currentPassword, "password_change");

        if (newPassword.equals(currentPassword)) {
            throw ApiException.badRequest("Your new password must be different from your current one.");
        }
        Optional<String> passwordProblem = policy.check(newPassword, user.username(), user.email());
        if (passwordProblem.isPresent()) {
            SecurityLog.failure("password_change", ctx, user.id(), "password rejected by policy");
            throw ApiException.badRequest(passwordProblem.get());
        }
        requireCodeIfOn(ctx, user, req.code(), "password_change");

        // Ends every session and any login waiting for its two-step code in the same statement
        // (someone may have known the old password), then starts a fresh session here so this
        // browser stays logged in. Two-step verification stays on.
        users.changePassword(user.id(), hasher.hash(newPassword));
        startSession(ctx, user);
        SecurityLog.success("password_change", ctx, user.id());
        ctx.status(204);
    }

    /**
     * Changes the signed-in user's username. Same rules as at sign-up (3-30 letters, numbers or
     * underscores, unique ignoring case), and the current password is needed here too.
     * Returns the updated user so the page can show the new name.
     */
    private void handleChangeUsername(Context ctx) {
        User user = requireUser(ctx);
        ChangeUsernameRequest req = RequestBodies.parse(ctx, ChangeUsernameRequest.class);
        String username = req.username() == null ? "" : req.username().trim();
        String password = req.password() == null ? "" : req.password();
        if (!isValidUsername(username)) {
            throw ApiException.badRequest(USERNAME_RULES);
        }

        requireCurrentPassword(ctx, user, password, "username_change");

        if (username.equals(user.username())) {
            ctx.json(Map.of("user", user));
            return;
        }
        User updated = users.updateUsername(user.id(), username);
        SecurityLog.success("username_change", ctx, user.id());
        ctx.json(Map.of("user", updated));
    }

    /**
     * Re-checks the signed-in user's password before deleting the account or changing the password
     * or username (re-authentication). Wrong passwords count against the same limits as failed
     * logins, so a stolen session gives no extra guesses. Wrong passwords are 403, not 401, so the
     * page doesn't think the session ended.
     */
    void requireCurrentPassword(Context ctx, User user, String password, String event) {
        if (password.isEmpty()) {
            throw ApiException.badRequest("Enter your current password.");
        }
        String ip = ctx.ip();
        String email = user.email();
        if (PasswordPolicy.length(password) > PasswordPolicy.MAX_LENGTH) {
            loginFailures.recordJunk(ip);
            SecurityLog.failure(event, ctx, user.id(), "oversized input");
            throw ApiException.forbidden(WRONG_PASSWORD);
        }
        if (!loginFailures.tryStart(ip, email)) {
            SecurityLog.failure(event, ctx, user.id(), "rate limited");
            throw ApiException.tooManyRequests("Too many wrong passwords. Please try again in "
                    + loginFailures.window().toMinutes() + " minutes.");
        }
        Optional<UserRepository.Credentials> found = users.findByEmail(email);
        if (found.isEmpty() || found.get().user().id() != user.id()
                || !hasher.verify(password, found.get().passwordHash())) {
            SecurityLog.failure(event, ctx, user.id(), "wrong password");
            throw ApiException.forbidden(WRONG_PASSWORD);
        }
        loginFailures.succeeded(ip, email);
    }

    /**
     * With two-step verification on, also needs a current app code or an unused recovery code
     * (NIST SP 800-63B rev. 4 §2.2.3 asks for re-authentication at the same assurance level as the
     * login; OWASP ASVS 4.0 V2.8 and V3.7.1). Does nothing when it's off. Called after the password
     * check, with the same limits on guesses as the login's code step. A wrong code is 403, like a
     * wrong password, so the page doesn't think the session ended.
     */
    void requireCodeIfOn(Context ctx, User user, String code, String event) {
        if (mfa.isEnabled(user.id()) && mfa.checkCode(ctx, user.id(), code, event) == Mfa.CodeCheck.WRONG) {
            throw ApiException.forbidden(WRONG_CODE);
        }
    }

    /**
     * Whether the user has two-step verification on. Turning it on ends every other session, so
     * when it's on, the session asking has passed a code (at login, or when it was turned on).
     * AdminController requires it for admins.
     */
    public boolean twoStepOn(long userId) {
        return mfa.isEnabled(userId);
    }

    /**
     * Gives this browser a new session after turning two-step verification on, which ended all of
     * the account's sessions (see MfaRepository.enable).
     */
    void startNewSession(Context ctx, User user) {
        startSession(ctx, user);
    }

    /** GET /api/auth/me: the logged-in user, or 401. The page calls it on load to restore a login. */
    private void handleMe(Context ctx) {
        User user = requireUser(ctx);
        ctx.json(Map.of("user", user));
    }

    /** Looks up the logged-in user from the session cookie. Other controllers can reuse this. */
    public Optional<User> currentUser(Context ctx) {
        String token = ctx.cookie(cookieName);
        // Our tokens are always 43 base64url characters; reject anything else without a DB lookup.
        if (token == null || !SESSION_TOKEN.matcher(token).matches()) {
            return Optional.empty();
        }
        return sessions.findUser(token);
    }

    /** The logged-in user, or a 401 "Not logged in." for routes that need a session. */
    public User requireUser(Context ctx) {
        return currentUser(ctx).orElseThrow(ApiException::notLoggedIn);
    }

    /**
     * Always issues a brand-new session (prevents session fixation) and ends any session the
     * browser already had, so signing up or logging in as someone else never leaves the previous
     * account's session alive in the database.
     */
    private void startSession(Context ctx, User user) {
        String oldToken = ctx.cookie(cookieName);
        if (oldToken != null && SESSION_TOKEN.matcher(oldToken).matches()) {
            sessions.delete(oldToken);
        }
        String token = sessions.create(user.id());
        setCookie(ctx, cookieName, token, sessions.lifetime().toSeconds());
    }

    /**
     * Writes the Set-Cookie header by hand so every security attribute is explicit:
     * <ul>
     *   <li>HttpOnly: JavaScript can't read the cookie, so an XSS bug can't steal the session.</li>
     *   <li>SameSite=Strict: the browser won't send it on requests started by other websites.</li>
     *   <li>Secure (production only): only sent over HTTPS. Local dev is plain HTTP, where a
     *       Secure cookie would never be sent back.</li>
     * </ul>
     * A Max-Age of 0 deletes the cookie (used by logout). Added rather than set, since finishing
     * a two-step login clears the pending-login cookie and sets the session in one response.
     */
    private void setCookie(Context ctx, String name, String value, long maxAgeSeconds) {
        StringBuilder cookie = new StringBuilder()
                .append(name).append('=').append(value)
                .append("; Path=/")
                .append("; Max-Age=").append(maxAgeSeconds)
                .append("; HttpOnly")
                .append("; SameSite=Strict");
        if (secureCookies) {
            cookie.append("; Secure");
        }
        ctx.res().addHeader("Set-Cookie", cookie.toString());
    }

    /** Tells the browser to drop the cookie (empty value, Max-Age 0). */
    private void clearCookie(Context ctx, String name) {
        setCookie(ctx, name, "", 0);
    }

    // Emails are compared and stored lowercase so "Alice@X.com" and "alice@x.com" are one account.
    static String normalizeEmail(String email) {
        return email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
    }

    /** Expects an already normalized email. Same rule as users_email_format in R__schema.sql and validation.ts. */
    static boolean isValidEmail(String email) {
        return email.length() <= MAX_EMAIL && EMAIL.matcher(email).matches();
    }

    /** {@link #MIN_USERNAME}-{@link #MAX_USERNAME} letters, numbers or underscores. Same rule as the database CHECK and validation.ts. */
    static boolean isValidUsername(String username) {
        return USERNAME.matcher(username).matches();
    }
}
