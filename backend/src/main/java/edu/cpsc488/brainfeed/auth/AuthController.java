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
 * Account and login endpoints: register, login, logout, and "who am I" ({@code /api/auth/me}).
 * The request/response shapes are listed in the README's "Auth API" table.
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
    private static final Pattern USERNAME = Pattern.compile("^[A-Za-z0-9_]{3,30}$");
    // Shape of a token from SessionRepository.create: 43 base64url characters.
    private static final Pattern SESSION_TOKEN = Pattern.compile("^[A-Za-z0-9_-]{43}$");

    // Deliberately doesn't say which part was wrong, so it can't be used to test whether an email
    // has an account.
    private static final String BAD_CREDENTIALS = "Incorrect email or password.";
    private static final String WRONG_PASSWORD = "That password isn't right.";

    // JSON request bodies. Jackson rejects bodies with any other fields (see App.java).
    record LoginRequest(String email, String password) {
    }

    record RegisterRequest(String email, String username, String password) {
    }

    record DeleteAccountRequest(String password) {
    }

    record ChangePasswordRequest(String currentPassword, String newPassword) {
    }

    record ChangeUsernameRequest(String username, String password) {
    }    

    private final UserRepository users;
    private final SessionRepository sessions;
    private final PasswordHasher hasher;
    private final PasswordPolicy policy;
    private final boolean secureCookies;
    // With HTTPS, the __Host- prefix makes the browser refuse the cookie unless it's Secure,
    // host-only and Path=/, so a subdomain can't overwrite it (OWASP Session Management).
    private final String cookieName;
    // Verified when the email doesn't exist, so a failed login takes the same time whether or not
    // the account exists (prevents account enumeration by timing).
    private final String dummyHash;

    // Failed logins: 10 per IP, 10 per account from one IP, 100 per account overall, per 15 minutes.
    // See LoginThrottle for why the overall account limit is the loose one.
    private final LoginThrottle loginFailures = new LoginThrottle();
    // 20 signup attempts per hour per IP.
    private final LoginRateLimiter registrations = new LoginRateLimiter(20, Duration.ofHours(1));

    public AuthController(UserRepository users, SessionRepository sessions, PasswordHasher hasher,
                          PasswordPolicy policy, boolean secureCookies) {
        this.users = users;
        this.sessions = sessions;
        this.hasher = hasher;
        this.policy = policy;
        this.secureCookies = secureCookies;
        this.cookieName = secureCookies ? "__Host-brainfeed_session" : "brainfeed_session";
        this.dummyHash = hasher.hash("dummy password used only for timing equalization");
    }

    /** Adds the /api/auth routes. */
    public void register(RoutesConfig routes) {
        routes.post("/api/auth/register", this::handleRegister);
        routes.post("/api/auth/login", this::handleLogin);
        routes.post("/api/auth/logout", this::handleLogout);
        routes.get("/api/auth/me", this::handleMe);
        routes.delete("/api/me/account", this::handleDeleteAccount);
        routes.put("/api/me/password", this::handleChangePassword);
        routes.put("/api/me/username", this::handleChangeUsername);
    }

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
            throw ApiException.badRequest("Username must be 3-30 characters: letters, numbers, or underscores.");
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

    private void handleLogin(Context ctx) {
        LoginRequest req = RequestBodies.parse(ctx, LoginRequest.class);
        String email = normalizeEmail(req.email());
        String password = req.password() == null ? "" : req.password();

        if (email.isEmpty() || password.isEmpty()) {
            throw ApiException.badRequest("Email and password are required.");
        }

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
        sessions.deleteExpired();

        User user = found.get().user();
        users.recordLogin(user.id(), ctx.ip());
        SecurityLog.success("login", ctx, user.id());
        startSession(ctx, user);
        ctx.json(Map.of("user", user));
    }

    private ApiException loginThrottled(Context ctx) {
        SecurityLog.failure("login", ctx, null, "rate limited");
        return ApiException.tooManyRequests("Too many failed login attempts. Please try again in "
                + loginFailures.window().toMinutes() + " minutes.");
    }

    private void handleLogout(Context ctx) {
        Optional<User> user = currentUser(ctx);
        String token = ctx.cookie(cookieName);
        if (token != null) {
            sessions.delete(token);
        }
        user.ifPresent(u -> SecurityLog.success("logout", ctx, u.id()));
        setSessionCookie(ctx, "", 0);
        ctx.status(204);
    }

    /**
     * Deletes the signed-in user's account for good. The current password is required even with a
     * valid session (re-authentication, ASVS V3/V6), so someone who finds a logged-in laptop or
     * steals a cookie can't erase the account. Wrong passwords count against the same limits as
     * failed logins for this account and IP, so this endpoint gives no extra guesses.
     */
    private void handleDeleteAccount(Context ctx) {
        User user = currentUser(ctx)
                .orElseThrow(() -> ApiException.unauthorized("Not logged in."));
        DeleteAccountRequest req = RequestBodies.parse(ctx, DeleteAccountRequest.class);
        String password = req.password() == null ? "" : req.password();
        if (password.isEmpty()) {
            throw ApiException.badRequest("Enter your password to delete your account.");
        }

        String ip = ctx.ip();
        String email = user.email();
        // 403 rather than 401 for a wrong password, so the page doesn't mistake it for a lost session.
        if (PasswordPolicy.length(password) > PasswordPolicy.MAX_LENGTH) {
            loginFailures.recordJunk(ip);
            SecurityLog.failure("account_delete", ctx, user.id(), "oversized input");
            throw ApiException.forbidden(WRONG_PASSWORD);
        }
        if (!loginFailures.tryStart(ip, email)) {
            SecurityLog.failure("account_delete", ctx, user.id(), "rate limited");
            throw ApiException.tooManyRequests("Too many wrong passwords. Please try again in "
                    + loginFailures.window().toMinutes() + " minutes.");
        }
        Optional<UserRepository.Credentials> found = users.findByEmail(email);
        if (found.isEmpty() || found.get().user().id() != user.id()
                || !hasher.verify(password, found.get().passwordHash())) {
            SecurityLog.failure("account_delete", ctx, user.id(), "wrong password");
            throw ApiException.forbidden(WRONG_PASSWORD);
        }
        loginFailures.succeeded(ip, email);

        switch (users.delete(user.id())) {
            case LAST_ADMIN -> {
                SecurityLog.failure("account_delete", ctx, user.id(), "last admin");
                throw ApiException.conflict(
                        "You're the only admin. Make someone else an admin before deleting this account.");
            }
            case NOT_FOUND -> throw ApiException.unauthorized("Not logged in.");
            // Only the id, which no longer points at anyone; never the email.
            case DELETED -> SecurityLog.success("account_deleted", ctx, user.id());
        }
        // The sessions went with the account (ON DELETE CASCADE); this clears the browser's copy.
        setSessionCookie(ctx, "", 0);
        ctx.status(204);
    }

    /**
     * Changes the signed-in user's password. Needs the current password (re-authentication, like
     * deleting the account), and the new one must pass the same rules as at sign-up (length,
     * not the email or username, not in a known breach). Afterwards every session of the account
     * is ended, on every device, and this browser gets a brand-new one so it stays signed in.
     */
    private void handleChangePassword(Context ctx) {
        User user = currentUser(ctx)
                .orElseThrow(() -> ApiException.unauthorized("Not logged in."));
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

        users.updatePassword(user.id(), hasher.hash(newPassword));
        // Sign out everywhere else (someone may have known the old password), then start a fresh
        // session here so this browser stays logged in.
        sessions.deleteAllForUser(user.id());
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
        User user = currentUser(ctx)
                .orElseThrow(() -> ApiException.unauthorized("Not logged in."));
        ChangeUsernameRequest req = RequestBodies.parse(ctx, ChangeUsernameRequest.class);
        String username = req.username() == null ? "" : req.username().trim();
        String password = req.password() == null ? "" : req.password();
        if (!isValidUsername(username)) {
            throw ApiException.badRequest("Username must be 3-30 characters: letters, numbers, or underscores.");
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
     * Re-checks the signed-in user's password before an account change. Wrong passwords count
     * against the same limits as failed logins (like deleting the account), so a stolen session
     * gives no extra guesses. Wrong passwords are 403, not 401, so the page doesn't think the
     * session ended.
     */
    private void requireCurrentPassword(Context ctx, User user, String password, String event) {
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
        
    private void handleMe(Context ctx) {
        User user = currentUser(ctx)
                .orElseThrow(() -> ApiException.unauthorized("Not logged in."));
        ctx.json(Map.of("user", user));
    }

    /** Looks up the logged-in user from the session cookie. Other controllers can reuse this. */
    public Optional<User> currentUser(Context ctx) {
        String token = ctx.cookie(cookieName);
        // Our tokens are always 43 base64url characters; reject anything else without a DB lookup.
        if (token == null || !SESSION_TOKEN.matcher(token).matches()) {
            return Optional.empty();
        }
        return sessions.findUserId(token).flatMap(users::findById);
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
        setSessionCookie(ctx, token, sessions.lifetime().toSeconds());
    }

    /**
     * Writes the Set-Cookie header by hand so every security attribute is explicit:
     * <ul>
     *   <li>HttpOnly: JavaScript can't read the cookie, so an XSS bug can't steal the session.</li>
     *   <li>SameSite=Strict: the browser won't send it on requests started by other websites.</li>
     *   <li>Secure (production only): only sent over HTTPS. Local dev is plain HTTP, where a
     *       Secure cookie would never be sent back.</li>
     * </ul>
     * A Max-Age of 0 deletes the cookie (used by logout).
     */
    private void setSessionCookie(Context ctx, String value, long maxAgeSeconds) {
        StringBuilder cookie = new StringBuilder()
                .append(cookieName).append('=').append(value)
                .append("; Path=/")
                .append("; Max-Age=").append(maxAgeSeconds)
                .append("; HttpOnly")
                .append("; SameSite=Strict");
        if (secureCookies) {
            cookie.append("; Secure");
        }
        ctx.header("Set-Cookie", cookie.toString());
    }

    // Emails are compared and stored lowercase so "Alice@X.com" and "alice@x.com" are one account.
    static String normalizeEmail(String email) {
        return email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
    }

    /** Expects an already normalized email. Same rule as users_email_format in R__schema.sql and validation.ts. */
    static boolean isValidEmail(String email) {
        return email.length() <= MAX_EMAIL && EMAIL.matcher(email).matches();
    }

    static boolean isValidUsername(String username) {
        return USERNAME.matcher(username).matches();
    }
}
