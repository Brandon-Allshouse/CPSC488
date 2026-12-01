package edu.cpsc488.brainfeed.auth;

import edu.cpsc488.brainfeed.db.TestDatabase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// The two-step verification tables, against the real test database (see TestDatabase).
class MfaRepositoryTest {

    final SecretCipher cipher = new SecretCipher(TestMfa.KEY);
    final RecoveryCodes hasher = new RecoveryCodes(TestMfa.PEPPER);
    MfaRepository repository;
    long user;

    @BeforeEach
    void setUp() {
        repository = new MfaRepository(TestDatabase.get());
        TestDatabase.reset();
        user = TestDatabase.addUser("testuser");
    }

    List<String> enable(long userId) {
        assertTrue(repository.savePendingSecret(userId, cipher.encrypt(Totp.newSecret(), userId)));
        byte[] stored = repository.findSecret(userId).orElseThrow().encrypted();
        List<String> codes = RecoveryCodes.generate();
        assertTrue(repository.enable(userId, stored, 100, hashes(codes)));
        return codes;
    }

    List<String> hashes(List<String> codes) {
        return codes.stream().map(hasher::hash).toList();
    }

    @Test
    void setupStartedAgainInAnotherTabCantBeTurnedOnWithTheOldCode() {
        repository.savePendingSecret(user, cipher.encrypt(Totp.newSecret(), user));
        byte[] checked = repository.findSecret(user).orElseThrow().encrypted();
        // the other tab swaps in a new secret after this one's code was checked
        repository.savePendingSecret(user, cipher.encrypt(Totp.newSecret(), user));
        assertFalse(repository.enable(user, checked, 100, hashes(RecoveryCodes.generate())));
        assertFalse(repository.isEnabled(user));
        assertEquals(0, repository.recoveryCodesLeft(user));
    }

    @Test
    void newRecoveryCodesNeedItOn() {
        assertFalse(repository.replaceRecoveryCodes(user, hashes(RecoveryCodes.generate())));
        enable(user);
        repository.disable(user);
        assertFalse(repository.replaceRecoveryCodes(user, hashes(RecoveryCodes.generate())));
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM mfa_recovery_codes"));
    }

    @Test
    void newRecoveryCodesMadeManyTimesAtOnceLeaveExactlyOneSet() throws Exception {
        enable(user);
        assertEquals(10, countTrue(10, () -> repository.replaceRecoveryCodes(user, hashes(RecoveryCodes.generate()))));
        assertEquals(RecoveryCodes.COUNT, repository.recoveryCodesLeft(user));
    }

    @Test
    void setupOnlyCountsOnceConfirmed() {
        assertTrue(repository.savePendingSecret(user, cipher.encrypt(Totp.newSecret(), user)));
        assertFalse(repository.isEnabled(user));
        enable(TestDatabase.addUser("otheruser"));
        assertFalse(repository.isEnabled(user));
    }

    @Test
    void startingSetupAgainCantReplaceAWorkingSecret() {
        enable(user);
        byte[] before = repository.findSecret(user).orElseThrow().encrypted();
        assertFalse(repository.savePendingSecret(user, cipher.encrypt(Totp.newSecret(), user)));
        assertTrue(Arrays.equals(before, repository.findSecret(user).orElseThrow().encrypted()));
        assertTrue(repository.isEnabled(user));
    }

    @Test
    void anUnconfirmedSecretCanBeReplaced() {
        repository.savePendingSecret(user, cipher.encrypt(Totp.newSecret(), user));
        byte[] first = repository.findSecret(user).orElseThrow().encrypted();
        assertTrue(repository.savePendingSecret(user, cipher.encrypt(Totp.newSecret(), user)));
        assertFalse(Arrays.equals(first, repository.findSecret(user).orElseThrow().encrypted()));
    }

    @Test
    void aStepCanOnlyBeUsedOnceAndNeverAnOlderOne() {
        enable(user);
        // enable() used step 100
        assertFalse(repository.claimStep(user, 100, true));
        assertFalse(repository.claimStep(user, 99, true));
        assertTrue(repository.claimStep(user, 101, true));
        assertFalse(repository.claimStep(user, 101, true));
        // the pending secret's steps are separate from a confirmed one's
        assertFalse(repository.claimStep(user, 102, false));
    }

    @Test
    void theSameStepSentManyTimesAtOnceWorksOnce() throws Exception {
        enable(user);
        assertEquals(1, countTrue(20, () -> repository.claimStep(user, 200, true)));
    }

    @Test
    void recoveryCodesWorkOnceEach() throws Exception {
        List<String> codes = enable(user);
        assertEquals(10, repository.recoveryCodesLeft(user));
        String first = hasher.hash(codes.get(0));
        assertEquals(1, countTrue(20, () -> repository.useRecoveryCode(user, first)));
        assertEquals(9, repository.recoveryCodesLeft(user));
        // someone else's code doesn't work on this account
        List<String> others = enable(TestDatabase.addUser("otheruser"));
        assertFalse(repository.useRecoveryCode(user, hasher.hash(others.get(0))));
    }

    @Test
    void onlyHashesAreStored() {
        List<String> codes = enable(user);
        for (String code : codes) {
            assertEquals(0, TestDatabase.number("SELECT count(*) FROM mfa_recovery_codes WHERE code_hash = ?",
                    code.replace("-", "")));
        }
        // the database itself refuses anything that isn't a 64-character hex hash
        assertThrows(RuntimeException.class, () -> TestDatabase.exec(
                "INSERT INTO mfa_recovery_codes (user_id, code_hash) VALUES (?, ?)", user, codes.get(0)));
        assertThrows(RuntimeException.class, () -> TestDatabase.exec(
                "UPDATE user_mfa SET secret_encrypted = ? WHERE user_id = ?", Totp.newSecret(), user));
    }

    @Test
    void newRecoveryCodesReplaceTheOldOnes() {
        List<String> old = enable(user);
        List<String> fresh = RecoveryCodes.generate();
        assertTrue(repository.replaceRecoveryCodes(user, hashes(fresh)));
        assertFalse(repository.useRecoveryCode(user, hasher.hash(old.get(1))));
        assertTrue(repository.useRecoveryCode(user, hasher.hash(fresh.get(1))));
        assertEquals(9, repository.recoveryCodesLeft(user));
    }

    @Test
    void recoveryCodesDontWorkWhileSetupIsUnfinished() {
        repository.savePendingSecret(user, cipher.encrypt(Totp.newSecret(), user));
        List<String> codes = RecoveryCodes.generate();
        assertFalse(repository.replaceRecoveryCodes(user, hashes(codes)));
        // even codes that somehow got stored don't count until setup is confirmed
        TestDatabase.exec("INSERT INTO mfa_recovery_codes (user_id, code_hash) VALUES (?, ?)", user, hasher.hash(codes.get(0)));
        assertFalse(repository.useRecoveryCode(user, hasher.hash(codes.get(0))));
    }

    @Test
    void aPendingLoginWorksOnceAndOnlyStoresAHash() throws Exception {
        String token = repository.createPendingLogin(user, Duration.ofMinutes(5));
        assertEquals(43, token.length());
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM mfa_pending_logins WHERE token_hash = ?", token));
        assertEquals(user, repository.findPendingLogin(token).orElseThrow().userId());
        assertEquals(1, countTrue(20, () -> repository.consumePendingLogin(token)));
        assertTrue(repository.findPendingLogin(token).isEmpty());
    }

    @Test
    void anExpiredPendingLoginIsIgnoredAndCleanedUp() {
        String token = repository.createPendingLogin(user, Duration.ofMinutes(5));
        TestDatabase.exec("UPDATE mfa_pending_logins SET expires_at = now() - interval '1 second'");
        assertTrue(repository.findPendingLogin(token).isEmpty());
        assertFalse(repository.consumePendingLogin(token));
        repository.deleteExpiredPendingLogins();
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM mfa_pending_logins"));
    }

    @Test
    void fiveWrongCodesEndAPendingLogin() {
        String token = repository.createPendingLogin(user, Duration.ofMinutes(5));
        for (int i = 1; i < 5; i++) {
            assertTrue(repository.failPendingLogin(token, 5), "attempt " + i);
        }
        assertFalse(repository.failPendingLogin(token, 5));
        assertTrue(repository.findPendingLogin(token).isEmpty());
        assertFalse(repository.failPendingLogin(token, 5));
    }

    @Test
    void turningItOffRemovesEverything() {
        enable(user);
        repository.createPendingLogin(user, Duration.ofMinutes(5));
        long other = TestDatabase.addUser("otheruser");
        enable(other);
        repository.disable(user);
        for (String table : new String[]{"user_mfa", "mfa_recovery_codes", "mfa_pending_logins"}) {
            assertEquals(0, TestDatabase.number("SELECT count(*) FROM " + table + " WHERE user_id = ?", user), table);
        }
        assertTrue(repository.isEnabled(other));
        assertNotEquals(0, repository.recoveryCodesLeft(other));
    }

    /** Runs the same call from many threads at once and counts how many returned true. */
    static int countTrue(int threads, Callable<Boolean> call) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<Boolean>> results = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                results.add(pool.submit(call));
            }
            int count = 0;
            for (Future<Boolean> result : results) {
                if (result.get()) {
                    count++;
                }
            }
            return count;
        } finally {
            pool.shutdownNow();
        }
    }
}
