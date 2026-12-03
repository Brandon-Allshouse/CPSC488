package edu.cpsc488.brainfeed.auth;

import com.fasterxml.jackson.databind.JsonNode;
import edu.cpsc488.brainfeed.ApiServer;
import edu.cpsc488.brainfeed.db.TestDatabase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

// Two-step verification over real HTTP against the real test database: setup, the login code step,
// replays, drift, recovery codes, limits, turning it off (SECURITY.md, NIST SP 800-63B).
class MfaApiTest {

    static final String PASSWORD = AuthApiTest.PASSWORD;
    static final String LOGIN = AuthApiTest.LOGIN;
    static final String PASSWORD_JSON = "{\"password\":\"" + PASSWORD + "\"}";

    /** A clock the test moves forward, so it knows which code the server expects. */
    static final class TestClock extends Clock {
        volatile Instant now = Instant.parse("2026-12-01T12:00:00Z");

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }

        void nextStep() {
            now = now.plusSeconds(Totp.STEP_SECONDS);
        }
    }

    @TempDir
    Path folder;

    ApiServer server;
    TestClock clock;
    Path logFile;

    // Login plus two-step routes on the test database, with the test's own clock for the codes.
    ApiServer start(boolean https) {
        var data = TestDatabase.get();
        Mfa mfa = TestMfa.service(data, clock);
        AuthController auth = new AuthController(new UserRepository(data),
                new SessionRepository(data, Duration.ofDays(7), Duration.ofHours(24)),
                new PasswordHasher(TestMfa.PEPPER, 2), new PasswordPolicy(password -> false), mfa, https);
        return new ApiServer(https, routes -> {
            auth.register(routes);
            new MfaController(auth, mfa).register(routes);
        });
    }

    @BeforeEach
    void setUp() {
        TestDatabase.reset();
        clock = new TestClock();
        logFile = folder.resolve("security.log");
        SecurityLog.writeTo(new SecurityLogFile(logFile, 1_000_000));
        server = start(false);
    }

    @AfterEach
    void stop() {
        SecurityLog.writeTo(null);
        server.close();
    }

    // --- helpers ---

    long now() {
        return Totp.stepAt(clock.now);
    }

    String code(byte[] secret) {
        return Totp.code(secret, now());
    }

    String codeJson(String code) {
        return "{\"code\":\"" + code + "\"}";
    }

    String passwordAndCode(String code) {
        return "{\"password\":\"" + PASSWORD + "\",\"code\":\"" + code + "\"}";
    }

    /** Signs up, turns two-step verification on and returns the secret. */
    byte[] signUpWithMfa() {
        server.send("POST", "/api/auth/register", AuthApiTest.REGISTER);
        return turnOn();
    }

    byte[] turnOn() {
        HttpResponse<String> setup = server.send("POST", "/api/me/mfa/setup", PASSWORD_JSON);
        assertEquals(200, setup.statusCode(), setup.body());
        byte[] secret = TotpTest.fromBase32(server.json(setup).get("secret").asText());
        HttpResponse<String> enable = server.send("POST", "/api/me/mfa/enable", codeJson(code(secret)));
        assertEquals(200, enable.statusCode(), enable.body());
        recoveryCodes = new ArrayList<>();
        server.json(enable).get("recoveryCodes").forEach(c -> recoveryCodes.add(c.asText()));
        clock.nextStep();
        return secret;
    }

    List<String> recoveryCodes;

    /** Logs out, forgets cookies and enters the right password, which now asks for a code. */
    void passwordStep() {
        server.send("POST", "/api/auth/logout", null);
        server.clearCookies();
        HttpResponse<String> login = server.send("POST", "/api/auth/login", LOGIN);
        assertEquals(200, login.statusCode(), login.body());
        assertTrue(server.json(login).get("mfaRequired").asBoolean());
    }

    String changePassword(String newPassword, String code) {
        return "{\"currentPassword\":\"" + PASSWORD + "\",\"newPassword\":\"" + newPassword + "\""
                + (code == null ? "" : ",\"code\":\"" + code + "\"") + "}";
    }

    String wrongCode(byte[] secret) {
        return String.format("%06d", (Integer.parseInt(code(secret)) + 500_000) % 1_000_000);
    }

    HttpResponse<String> codeStep(String code) {
        return server.send("POST", "/api/auth/mfa", codeJson(code));
    }

    // The Set-Cookie header for one cookie, or "" if the response didn't set it.
    String cookie(HttpResponse<String> response, String name) {
        return response.headers().allValues("Set-Cookie").stream()
                .filter(c -> c.startsWith(name + "="))
                .findFirst().orElse("");
    }

    // --- setup ---

    @Test
    void setupGivesASecretLinkAndQrCodeButChangesNothingUntilConfirmed() {
        server.send("POST", "/api/auth/register", AuthApiTest.REGISTER);
        assertFalse(server.json(server.get("/api/me/mfa")).get("enabled").asBoolean());

        HttpResponse<String> setup = server.send("POST", "/api/me/mfa/setup", PASSWORD_JSON);
        assertEquals(200, setup.statusCode());
        JsonNode body = server.json(setup);
        String secret = body.get("secret").asText();
        assertTrue(secret.matches("[A-Z2-7]{32}"), secret);
        assertTrue(body.get("uri").asText().startsWith("otpauth://totp/BrainFeed:test%40sru.edu?secret=" + secret));
        JsonNode qr = body.get("qr");
        assertEquals(qr.get("size").asInt(), qr.get("rows").size());
        assertTrue(qr.get("rows").get(0).asText().matches("[01]+"));

        // not on until a code confirms it, so logging in still only needs the password
        assertFalse(server.json(server.get("/api/me/mfa")).get("enabled").asBoolean());
        server.send("POST", "/api/auth/logout", null);
        HttpResponse<String> login = server.send("POST", "/api/auth/login", LOGIN);
        assertEquals("testuser", server.json(login).get("user").get("username").asText());
    }

    @Test
    void setupNeedsTheCurrentPassword() {
        server.send("POST", "/api/auth/register", AuthApiTest.REGISTER);
        assertEquals(403, server.send("POST", "/api/me/mfa/setup", "{\"password\":\"not the right password\"}").statusCode());
        assertEquals(400, server.send("POST", "/api/me/mfa/setup", "{}").statusCode());
        assertEquals(400, server.send("POST", "/api/me/mfa/setup", "{\"password\":\"x\",\"userId\":1}").statusCode());
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM user_mfa"));
    }

    @Test
    void aWrongFirstCodeLeavesItOff() {
        server.send("POST", "/api/auth/register", AuthApiTest.REGISTER);
        HttpResponse<String> setup = server.send("POST", "/api/me/mfa/setup", PASSWORD_JSON);
        byte[] secret = TotpTest.fromBase32(server.json(setup).get("secret").asText());
        String wrong = String.format("%06d", (Integer.parseInt(code(secret)) + 500_000) % 1_000_000);
        assertEquals(403, server.send("POST", "/api/me/mfa/enable", codeJson(wrong)).statusCode());
        assertEquals(400, server.send("POST", "/api/me/mfa/enable", codeJson("")).statusCode());
        assertFalse(server.json(server.get("/api/me/mfa")).get("enabled").asBoolean());
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM mfa_recovery_codes"));
    }

    @Test
    void enablingWithoutStartingSetupIs409() {
        server.send("POST", "/api/auth/register", AuthApiTest.REGISTER);
        assertEquals(409, server.send("POST", "/api/me/mfa/enable", codeJson("123456")).statusCode());
    }

    @Test
    void confirmingGivesTenRecoveryCodesStoredOnlyAsHashes() {
        byte[] secret = signUpWithMfa();
        assertEquals(10, recoveryCodes.size());
        JsonNode status = server.json(server.get("/api/me/mfa"));
        assertTrue(status.get("enabled").asBoolean());
        assertEquals(10, status.get("recoveryCodesLeft").asInt());
        for (String code : recoveryCodes) {
            assertEquals(0, TestDatabase.number("SELECT count(*) FROM mfa_recovery_codes WHERE code_hash LIKE ?",
                    "%" + code.replace("-", "") + "%"));
        }
        // the secret is stored encrypted (49 bytes), never as itself or its base32 text
        assertEquals(49, TestDatabase.number("SELECT octet_length(secret_encrypted) FROM user_mfa"));
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM user_mfa WHERE position(? in secret_encrypted) > 0",
                secret));
        // and it can't be restarted to swap the secret
        assertEquals(409, server.send("POST", "/api/me/mfa/setup", PASSWORD_JSON).statusCode());
    }

    // --- logging in ---

    @Test
    void theRightPasswordAsksForACodeWithoutStartingASession() {
        signUpWithMfa();
        server.send("POST", "/api/auth/logout", null);
        server.clearCookies();
        HttpResponse<String> login = server.send("POST", "/api/auth/login", LOGIN);
        assertEquals(200, login.statusCode());
        assertEquals("{\"mfaRequired\":true}", login.body());
        assertEquals("", cookie(login, "brainfeed_session"));
        String pending = cookie(login, "brainfeed_mfa");
        assertTrue(pending.contains("HttpOnly"), pending);
        assertTrue(pending.contains("SameSite=Strict"), pending);
        assertTrue(pending.contains("Max-Age=300"), pending);
        assertEquals(401, server.get("/api/auth/me").statusCode());
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM sessions"));
        // only the token's hash is stored
        assertEquals(1, TestDatabase.number("SELECT count(*) FROM mfa_pending_logins"));
        String token = pending.substring("brainfeed_mfa=".length(), pending.indexOf(';'));
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM mfa_pending_logins WHERE token_hash = ?", token));
    }

    @Test
    void wrongPasswordsLookTheSameWithOrWithoutTwoStep() {
        signUpWithMfa();
        server.send("POST", "/api/auth/register",
                "{\"email\":\"other@sru.edu\",\"username\":\"otheruser\",\"password\":\"" + PASSWORD + "\"}");
        server.clearCookies();
        HttpResponse<String> withMfa = server.send("POST", "/api/auth/login", AuthApiTest.WRONG);
        HttpResponse<String> without = server.send("POST", "/api/auth/login",
                "{\"email\":\"other@sru.edu\",\"password\":\"not the right password\"}");
        HttpResponse<String> unknown = server.send("POST", "/api/auth/login",
                "{\"email\":\"nobody@sru.edu\",\"password\":\"not the right password\"}");
        assertEquals(401, withMfa.statusCode());
        assertEquals(withMfa.body(), without.body());
        assertEquals(withMfa.body(), unknown.body());
        assertEquals("", cookie(withMfa, "brainfeed_mfa"));
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM mfa_pending_logins"));
    }

    @Test
    void aRightCodeFinishesTheLogin() {
        byte[] secret = signUpWithMfa();
        passwordStep();
        HttpResponse<String> response = codeStep(code(secret));
        assertEquals(200, response.statusCode(), response.body());
        assertEquals("testuser", server.json(response).get("user").get("username").asText());
        assertTrue(cookie(response, "brainfeed_session").contains("HttpOnly"));
        assertTrue(cookie(response, "brainfeed_mfa").contains("Max-Age=0"));
        assertEquals(200, server.get("/api/auth/me").statusCode());
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM mfa_pending_logins"));
    }

    @Test
    void codesWithSpacesWork() {
        byte[] secret = signUpWithMfa();
        passwordStep();
        String code = code(secret);
        assertEquals(200, codeStep(code.substring(0, 3) + " " + code.substring(3)).statusCode());
    }

    @Test
    void theSameCodeNeverWorksTwice() {
        byte[] secret = signUpWithMfa();
        passwordStep();
        String code = code(secret);
        assertEquals(200, codeStep(code).statusCode());
        passwordStep();
        // still inside its 30 seconds, but already used
        HttpResponse<String> replay = codeStep(code);
        assertEquals(401, replay.statusCode());
        assertEquals(401, server.get("/api/auth/me").statusCode());
        clock.nextStep();
        assertEquals(200, codeStep(code(secret)).statusCode());
    }

    @Test
    void onceACodeIsUsedOlderOnesStopWorking() {
        byte[] secret = signUpWithMfa();
        clock.nextStep();
        clock.nextStep();
        passwordStep();
        String older = Totp.code(secret, now() - 1);
        assertEquals(200, codeStep(code(secret)).statusCode());
        passwordStep();
        assertEquals(401, codeStep(older).statusCode());
    }

    @Test
    void oneStepOfClockDriftEitherSideIsAccepted() {
        byte[] secret = signUpWithMfa();
        // the step before now was used to turn it on, so move past it first
        clock.nextStep();
        clock.nextStep();
        passwordStep();
        assertEquals(200, codeStep(Totp.code(secret, now() - 1)).statusCode());
        clock.nextStep();
        clock.nextStep();
        passwordStep();
        assertEquals(200, codeStep(Totp.code(secret, now() + 1)).statusCode());
        clock.nextStep();
        clock.nextStep();
        clock.nextStep();
        passwordStep();
        String twoAhead = Totp.code(secret, now() + 2);
        boolean collides = false;
        for (long step = now() - 1; step <= now() + 1; step++) {
            collides |= twoAhead.equals(Totp.code(secret, step));
        }
        if (!collides) {
            assertEquals(401, codeStep(twoAhead).statusCode());
        }
    }

    @Test
    void theSameCodeSentManyTimesAtOnceLogsInOnce() throws Exception {
        byte[] secret = signUpWithMfa();
        passwordStep();
        String code = code(secret);
        ExecutorService pool = Executors.newFixedThreadPool(10);
        try {
            List<Future<Integer>> results = new ArrayList<>();
            for (int i = 0; i < 10; i++) {
                results.add(pool.submit(() -> codeStep(code).statusCode()));
            }
            int ok = 0;
            for (Future<Integer> result : results) {
                int status = result.get();
                assertTrue(status == 200 || status == 401, "status " + status);
                if (status == 200) {
                    ok++;
                }
            }
            assertEquals(1, ok);
        } finally {
            pool.shutdownNow();
        }
        assertEquals(1, TestDatabase.number("SELECT count(*) FROM sessions"));
    }

    @Test
    void aRecoveryCodeWorksOnce() {
        signUpWithMfa();
        String recovery = recoveryCodes.get(0);
        passwordStep();
        assertEquals(200, codeStep(recovery.toUpperCase()).statusCode());
        passwordStep();
        assertEquals(401, codeStep(recovery).statusCode());
        assertEquals(200, codeStep(recoveryCodes.get(1).replace("-", "")).statusCode());
        assertEquals(8, server.json(server.get("/api/me/mfa")).get("recoveryCodesLeft").asInt());
    }

    @Test
    void theCodeStepNeedsThePendingLoginCookie() {
        byte[] secret = signUpWithMfa();
        server.send("POST", "/api/auth/logout", null);
        server.clearCookies();
        // no password first
        assertEquals(401, codeStep(code(secret)).statusCode());
        // a made-up token
        HttpResponse<String> forged = server.send(server.builder("/api/auth/mfa")
                .header("Content-Type", "application/json")
                .header("Origin", ApiServer.ORIGIN)
                .header("Cookie", "brainfeed_mfa=" + "a".repeat(43))
                .POST(HttpRequest.BodyPublishers.ofString(codeJson(code(secret)))));
        assertEquals(401, forged.statusCode());
        assertEquals(401, server.get("/api/auth/me").statusCode());
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM sessions"));
    }

    @Test
    void aPendingLoginExpiresAfterFiveMinutes() {
        byte[] secret = signUpWithMfa();
        passwordStep();
        TestDatabase.exec("UPDATE mfa_pending_logins SET expires_at = now() - interval '1 second'");
        HttpResponse<String> late = codeStep(code(secret));
        assertEquals(401, late.statusCode());
        assertTrue(late.body().contains("timed out"), late.body());
    }

    @Test
    void fiveWrongCodesMeanEnteringThePasswordAgain() {
        byte[] secret = signUpWithMfa();
        passwordStep();
        String wrong = String.format("%06d", (Integer.parseInt(code(secret)) + 500_000) % 1_000_000);
        for (int i = 0; i < 4; i++) {
            assertEquals(401, codeStep(wrong).statusCode());
        }
        HttpResponse<String> fifth = codeStep(wrong);
        assertTrue(fifth.body().contains("password again"), fifth.body());
        // even the right code needs a new password step now
        assertEquals(401, codeStep(code(secret)).statusCode());
        passwordStep();
        assertEquals(200, codeStep(code(secret)).statusCode());
    }

    @Test
    void codeGuessesAreLimitedPerAccount() {
        byte[] secret = signUpWithMfa();
        String wrong = String.format("%06d", (Integer.parseInt(code(secret)) + 500_000) % 1_000_000);
        for (int i = 0; i < 10; i++) {
            if (i % 5 == 0) {
                passwordStep();
            }
            assertEquals(401, codeStep(wrong).statusCode(), "guess " + i);
        }
        passwordStep();
        // even the right code waits, so guessing can't continue
        assertEquals(429, codeStep(code(secret)).statusCode());
    }

    @Test
    void codeGuessesSentAllAtOnceStillStopAtTheLimit() throws Exception {
        server.send("POST", "/api/auth/register", AuthApiTest.REGISTER);
        HttpResponse<String> setup = server.send("POST", "/api/me/mfa/setup", PASSWORD_JSON);
        byte[] secret = TotpTest.fromBase32(server.json(setup).get("secret").asText());
        String wrong = String.format("%06d", (Integer.parseInt(code(secret)) + 500_000) % 1_000_000);
        // the limit is checked and counted in one step, so a burst can't all get a check
        ExecutorService pool = Executors.newFixedThreadPool(30);
        int checked = 0;
        try {
            List<Future<Integer>> results = new ArrayList<>();
            for (int i = 0; i < 30; i++) {
                results.add(pool.submit(() -> server.send("POST", "/api/me/mfa/enable", codeJson(wrong)).statusCode()));
            }
            for (Future<Integer> result : results) {
                int status = result.get();
                assertTrue(status == 403 || status == 429, "status " + status);
                if (status == 403) {
                    checked++;
                }
            }
        } finally {
            pool.shutdownNow();
        }
        assertEquals(10, checked);
        assertFalse(server.json(server.get("/api/me/mfa")).get("enabled").asBoolean());
        // the right code waits too
        assertEquals(429, server.send("POST", "/api/me/mfa/enable", codeJson(code(secret))).statusCode());
    }

    @Test
    void aChangedEncryptionKeyStillLetsRecoveryCodesIn() {
        byte[] secret = signUpWithMfa();
        server.close();
        var data = TestDatabase.get();
        byte[] otherKey = new byte[32];
        Mfa mfa = new Mfa(new MfaRepository(data), otherKey, TestMfa.PEPPER, clock);
        AuthController auth = new AuthController(new UserRepository(data),
                new SessionRepository(data, Duration.ofDays(7), Duration.ofHours(24)),
                new PasswordHasher(TestMfa.PEPPER, 2), new PasswordPolicy(password -> false), mfa, false);
        server = new ApiServer(auth::register);
        passwordStep();
        // the stored secret can't be decrypted: a wrong code, not a server error
        assertEquals(401, codeStep(code(secret)).statusCode());
        assertEquals(200, codeStep(recoveryCodes.get(0)).statusCode());
    }

    @Test
    void aBannedAccountCantFinishTheCodeStep() {
        byte[] secret = signUpWithMfa();
        passwordStep();
        TestDatabase.exec("UPDATE users SET banned_at = now(), ban_reason = 'spam'");
        assertEquals(401, codeStep(code(secret)).statusCode());
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM sessions"));
    }

    @Test
    void behindHttpsThePendingCookieIsSecureAndHostPrefixed() {
        server.close();
        server = start(true);
        // the test client talks plain HTTP, so it won't send Secure cookies back; turn it on directly
        server.send("POST", "/api/auth/register", AuthApiTest.REGISTER);
        TestDatabase.exec("INSERT INTO user_mfa (user_id, secret_encrypted, enabled_at) SELECT id, ?, now() FROM users",
                new byte[49]);
        HttpResponse<String> login = server.send("POST", "/api/auth/login", LOGIN);
        assertTrue(server.json(login).get("mfaRequired").asBoolean());
        String pending = cookie(login, "__Host-brainfeed_mfa");
        assertTrue(pending.contains("Secure"), pending);
        assertTrue(pending.contains("Path=/"), pending);
        assertTrue(pending.contains("HttpOnly"), pending);
    }

    // --- turning it off, new recovery codes, password changes ---

    @Test
    void turningItOffNeedsThePasswordAndACode() {
        byte[] secret = signUpWithMfa();
        assertEquals(403, server.send("DELETE", "/api/me/mfa",
                "{\"password\":\"not the right password\",\"code\":\"" + code(secret) + "\"}").statusCode());
        String wrong = String.format("%06d", (Integer.parseInt(code(secret)) + 500_000) % 1_000_000);
        assertEquals(403, server.send("DELETE", "/api/me/mfa", passwordAndCode(wrong)).statusCode());
        assertEquals(400, server.send("DELETE", "/api/me/mfa", PASSWORD_JSON).statusCode());
        assertTrue(server.json(server.get("/api/me/mfa")).get("enabled").asBoolean());

        assertEquals(204, server.send("DELETE", "/api/me/mfa", passwordAndCode(code(secret))).statusCode());
        assertFalse(server.json(server.get("/api/me/mfa")).get("enabled").asBoolean());
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM mfa_recovery_codes"));
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM user_mfa"));
        server.send("POST", "/api/auth/logout", null);
        assertTrue(server.json(server.send("POST", "/api/auth/login", LOGIN)).has("user"));
        // and it's off, so there's nothing to turn off
        assertEquals(409, server.send("DELETE", "/api/me/mfa", passwordAndCode("123456")).statusCode());
    }

    @Test
    void aRecoveryCodeCanTurnItOff() {
        signUpWithMfa();
        assertEquals(204, server.send("DELETE", "/api/me/mfa", passwordAndCode(recoveryCodes.get(3))).statusCode());
    }

    @Test
    void newRecoveryCodesReplaceTheOldOnes() {
        byte[] secret = signUpWithMfa();
        List<String> old = recoveryCodes;
        HttpResponse<String> response = server.send("POST", "/api/me/mfa/recovery-codes", passwordAndCode(code(secret)));
        assertEquals(200, response.statusCode());
        List<String> fresh = new ArrayList<>();
        server.json(response).get("recoveryCodes").forEach(c -> fresh.add(c.asText()));
        assertEquals(10, fresh.size());
        assertNotEquals(old, fresh);

        passwordStep();
        assertEquals(401, codeStep(old.get(0)).statusCode());
        assertEquals(200, codeStep(fresh.get(0)).statusCode());
        assertEquals(9, server.json(server.get("/api/me/mfa")).get("recoveryCodesLeft").asInt());
    }

    @Test
    void newRecoveryCodesNeedTheCode() {
        byte[] secret = signUpWithMfa();
        String wrong = String.format("%06d", (Integer.parseInt(code(secret)) + 500_000) % 1_000_000);
        assertEquals(403, server.send("POST", "/api/me/mfa/recovery-codes", passwordAndCode(wrong)).statusCode());
        assertEquals(403, server.send("POST", "/api/me/mfa/recovery-codes",
                "{\"password\":\"not the right password\",\"code\":\"" + recoveryCodes.get(0) + "\"}").statusCode());
        assertEquals(10, TestDatabase.number("SELECT count(*) FROM mfa_recovery_codes WHERE used_at IS NULL"));
    }

    @Test
    void changingThePasswordKeepsItOnButEndsHalfFinishedLogins() {
        byte[] secret = signUpWithMfa();
        // someone else got past the old password and is waiting for a code
        ApiServer other = start(false);
        try {
            HttpResponse<String> theirs = other.send("POST", "/api/auth/login", LOGIN);
            assertTrue(other.json(theirs).get("mfaRequired").asBoolean());
            assertEquals(204, server.send("PUT", "/api/me/password", changePassword("brave otter sings loudly", code(secret))).statusCode());
            assertEquals(401, other.send("POST", "/api/auth/mfa", codeJson(code(secret))).statusCode());
        } finally {
            other.close();
        }
        assertTrue(server.json(server.get("/api/me/mfa")).get("enabled").asBoolean());
        server.send("POST", "/api/auth/logout", null);
        HttpResponse<String> login = server.send("POST", "/api/auth/login",
                "{\"email\":\"test@sru.edu\",\"password\":\"brave otter sings loudly\"}");
        assertTrue(server.json(login).get("mfaRequired").asBoolean());
    }

    @Test
    void deletingTheAccountDeletesItsTwoStepData() {
        byte[] secret = signUpWithMfa();
        passwordStep();
        assertEquals(200, codeStep(code(secret)).statusCode());
        passwordStep();
        // one login left half-finished on purpose
        server.clearCookies();
        server.send("POST", "/api/auth/login", LOGIN);
        clock.nextStep();
        assertEquals(200, codeStep(code(secret)).statusCode());
        clock.nextStep();
        assertEquals(204, server.send("DELETE", "/api/me/account", passwordAndCode(code(secret))).statusCode());
        for (String table : new String[]{"user_mfa", "mfa_recovery_codes", "mfa_pending_logins"}) {
            assertEquals(0, TestDatabase.number("SELECT count(*) FROM " + table), table);
        }
    }

    // --- a code for deleting the account and changing the password ---

    @Test
    void deletingTheAccountNeedsACodeToo() {
        byte[] secret = signUpWithMfa();
        HttpResponse<String> noCode = server.send("DELETE", "/api/me/account", PASSWORD_JSON);
        assertEquals(400, noCode.statusCode());
        assertTrue(noCode.body().contains("Enter the code from your authenticator app."), noCode.body());
        HttpResponse<String> wrong = server.send("DELETE", "/api/me/account", passwordAndCode(wrongCode(secret)));
        assertEquals(403, wrong.statusCode());
        assertTrue(wrong.body().contains("That code isn't right."), wrong.body());
        // a right code with the wrong password doesn't get past the password check
        assertEquals(403, server.send("DELETE", "/api/me/account",
                "{\"password\":\"not the right password\",\"code\":\"" + code(secret) + "\"}").statusCode());
        assertEquals(1, TestDatabase.number("SELECT count(*) FROM users"));

        assertEquals(204, server.send("DELETE", "/api/me/account", passwordAndCode(code(secret))).statusCode());
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM users"));
    }

    @Test
    void aRecoveryCodeCanDeleteTheAccount() {
        signUpWithMfa();
        assertEquals(204, server.send("DELETE", "/api/me/account", passwordAndCode(recoveryCodes.get(0))).statusCode());
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM users"));
    }

    @Test
    void changingThePasswordNeedsACodeToo() {
        byte[] secret = signUpWithMfa();
        assertEquals(400, server.send("PUT", "/api/me/password", changePassword("brave otter sings loudly", null)).statusCode());
        assertEquals(403, server.send("PUT", "/api/me/password", changePassword("brave otter sings loudly", wrongCode(secret))).statusCode());
        server.send("POST", "/api/auth/logout", null);
        // still the old password
        assertTrue(server.json(server.send("POST", "/api/auth/login", LOGIN)).get("mfaRequired").asBoolean());
    }

    @Test
    void aRejectedNewPasswordDoesntUseUpTheCode() {
        byte[] secret = signUpWithMfa();
        String code = code(secret);
        assertEquals(400, server.send("PUT", "/api/me/password", changePassword("short", code)).statusCode());
        assertEquals(204, server.send("PUT", "/api/me/password", changePassword("brave otter sings loudly", code)).statusCode());
    }

    @Test
    void theSameCodeCantBeUsedTwiceForAccountChanges() {
        byte[] secret = signUpWithMfa();
        String code = code(secret);
        assertEquals(204, server.send("PUT", "/api/me/password", changePassword("brave otter sings loudly", code)).statusCode());
        assertEquals(403, server.send("DELETE", "/api/me/account",
                "{\"password\":\"brave otter sings loudly\",\"code\":\"" + code + "\"}").statusCode());
    }

    @Test
    void wrongCodesForAccountChangesCountTowardsTheSameLimit() {
        byte[] secret = signUpWithMfa();
        for (int i = 0; i < 10; i++) {
            assertEquals(403, server.send("DELETE", "/api/me/account", passwordAndCode(wrongCode(secret))).statusCode());
        }
        assertEquals(429, server.send("DELETE", "/api/me/account", passwordAndCode(code(secret))).statusCode());
        assertEquals(1, TestDatabase.number("SELECT count(*) FROM users"));
    }

    @Test
    void withTwoStepOffNoCodeIsNeededAndASentOneIsIgnored() {
        server.send("POST", "/api/auth/register", AuthApiTest.REGISTER);
        assertEquals(204, server.send("PUT", "/api/me/password", changePassword("brave otter sings loudly", "123456")).statusCode());
        assertEquals(204, server.send("DELETE", "/api/me/account", "{\"password\":\"brave otter sings loudly\"}").statusCode());
    }

    // --- turning it on signs out other devices ---

    @Test
    void turningItOnSignsOutEveryOtherDevice() {
        server.send("POST", "/api/auth/register", AuthApiTest.REGISTER);
        ApiServer other = start(false);
        ApiServer halfway = start(false);
        try {
            // another device signed in with only the password, and one that's partway into a login
            assertTrue(other.json(other.send("POST", "/api/auth/login", LOGIN)).has("user"));
            assertEquals(200, other.get("/api/auth/me").statusCode());

            byte[] secret = turnOn();
            assertEquals(401, other.get("/api/auth/me").statusCode());
            assertEquals(200, server.get("/api/auth/me").statusCode());
            assertEquals(1, TestDatabase.number("SELECT count(*) FROM sessions"));

            // signing back in on the other device now needs a code
            assertTrue(halfway.json(halfway.send("POST", "/api/auth/login", LOGIN)).get("mfaRequired").asBoolean());
            assertEquals(200, halfway.send("POST", "/api/auth/mfa", codeJson(code(secret))).statusCode());
        } finally {
            other.close();
            halfway.close();
        }
    }

    @Test
    void turningItOnGivesThisBrowserANewSessionCookie() {
        HttpResponse<String> register = server.send("POST", "/api/auth/register", AuthApiTest.REGISTER);
        String before = cookie(register, "brainfeed_session");
        HttpResponse<String> setup = server.send("POST", "/api/me/mfa/setup", PASSWORD_JSON);
        byte[] secret = TotpTest.fromBase32(server.json(setup).get("secret").asText());
        HttpResponse<String> enable = server.send("POST", "/api/me/mfa/enable", codeJson(code(secret)));
        String after = cookie(enable, "brainfeed_session");
        assertTrue(after.contains("HttpOnly"), after);
        assertNotEquals(before.split(";")[0], after.split(";")[0]);
    }

    @Test
    void aWrongFirstCodeSignsNobodyOut() {
        server.send("POST", "/api/auth/register", AuthApiTest.REGISTER);
        ApiServer other = start(false);
        try {
            other.send("POST", "/api/auth/login", LOGIN);
            HttpResponse<String> setup = server.send("POST", "/api/me/mfa/setup", PASSWORD_JSON);
            byte[] secret = TotpTest.fromBase32(server.json(setup).get("secret").asText());
            assertEquals(403, server.send("POST", "/api/me/mfa/enable", codeJson(wrongCode(secret))).statusCode());
            assertEquals(200, other.get("/api/auth/me").statusCode());
            assertEquals(2, TestDatabase.number("SELECT count(*) FROM sessions"));
        } finally {
            other.close();
        }
    }

    @Test
    void theSecurityLogRecordsEveryStepButNeverTheSecretOrCodes() throws Exception {
        byte[] secret = signUpWithMfa();
        passwordStep();
        String code = code(secret);
        codeStep(code);
        passwordStep();
        codeStep(code);
        codeStep(recoveryCodes.get(0));
        server.send("POST", "/api/me/mfa/recovery-codes", passwordAndCode(recoveryCodes.get(1)));
        clock.nextStep();
        server.send("DELETE", "/api/me/mfa", passwordAndCode(code(secret)));

        String log = Files.readString(logFile);
        for (String event : new String[]{"mfa_setup_started", "mfa_enabled", "login_password", "login_mfa",
                "code reused", "mfa_recovery_code_used", "mfa_recovery_codes_replaced", "mfa_disabled",
                "other sessions ended"}) {
            assertTrue(log.contains(event), event);
        }
        assertFalse(log.contains(Totp.base32(secret)));
        // (a 6-digit code isn't checked: it could turn up in a timestamp by chance)
        for (String recovery : recoveryCodes) {
            assertFalse(log.contains(recovery));
            assertFalse(log.contains(recovery.replace("-", "")));
        }
    }
}
