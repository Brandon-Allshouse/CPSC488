package edu.cpsc488.brainfeed.admin;

import edu.cpsc488.brainfeed.ApiException;
import edu.cpsc488.brainfeed.auth.User;
import org.junit.jupiter.api.Test;

import java.time.OffsetDateTime;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

// Tests the input checks and ban rules in AdminController, without a database. The SQL is tested
// in AdminRepositoryTest, and who can reach the routes in AccessControlTest.
class AdminControllerTest {

    private static final User ADMIN = new User(1, "admin@sru.edu", "testadmin", OffsetDateTime.now(), true);

    private static AdminRepository.AdminUser target(long id, boolean admin) {
        return new AdminRepository.AdminUser(id, "testuser", "test@sru.edu", OffsetDateTime.now(), admin, null, null,
                "192.0.2.1", "192.0.2.1", OffsetDateTime.now());
    }

    private static void assertBadRequest(Runnable code) {
        ApiException e = assertThrows(ApiException.class, code::run);
        assertEquals(400, e.status());
    }

    @Test
    void guestsGetNotLoggedIn() {
        ApiException e = assertThrows(ApiException.class, () -> AdminController.checkAdmin(Optional.empty()));
        assertEquals(401, e.status());
    }

    @Test
    void regularUsersAreForbidden() {
        User regular = new User(2, "test@sru.edu", "testuser", OffsetDateTime.now(), false);
        ApiException e = assertThrows(ApiException.class, () -> AdminController.checkAdmin(Optional.of(regular)));
        assertEquals(403, e.status());
    }

    @Test
    void adminsAreLetThrough() {
        assertEquals(ADMIN, AdminController.checkAdmin(Optional.of(ADMIN)));
    }

    @Test
    void adminCanBanARegularUser() {
        assertDoesNotThrow(() -> AdminController.checkCanBan(ADMIN, target(2, false)));
    }

    @Test
    void adminCantBanThemselves() {
        // otherwise the last admin could lock everyone out of the admin page
        assertBadRequest(() -> AdminController.checkCanBan(ADMIN, target(1, true)));
    }

    @Test
    void adminCantBanAnotherAdmin() {
        assertBadRequest(() -> AdminController.checkCanBan(ADMIN, target(3, true)));
    }

    @Test
    void reasonIsRequiredAndTrimmed() {
        assertEquals("spam", AdminController.checkReason("  spam  "));
        assertBadRequest(() -> AdminController.checkReason(null));
        assertBadRequest(() -> AdminController.checkReason("   "));
    }

    @Test
    void reasonCantBeTooLongOrHaveNewlines() {
        assertEquals("a".repeat(200), AdminController.checkReason("a".repeat(200)));
        assertBadRequest(() -> AdminController.checkReason("a".repeat(201)));
        // a newline could be used to fake extra lines in the logs
        assertBadRequest(() -> AdminController.checkReason("spam\nevent=login outcome=success"));
        // these aren't ASCII control characters but still start a new line on the page and in the CSV
        assertBadRequest(() -> AdminController.checkReason("spam second line"));
        assertBadRequest(() -> AdminController.checkReason("spam second line"));
        assertBadRequest(() -> AdminController.checkReason("spam\u0085second line"));
        assertEquals("café spam, see video", AdminController.checkReason("café spam, see video"));
    }

    @Test
    void readsOnlyPositiveUserIds() {
        assertEquals(42, AdminController.parseUserId("42"));
        assertBadRequest(() -> AdminController.parseUserId("0"));
        assertBadRequest(() -> AdminController.parseUserId("-1"));
        assertBadRequest(() -> AdminController.parseUserId("abc"));
        assertBadRequest(() -> AdminController.parseUserId("1 OR 1=1"));
        assertBadRequest(() -> AdminController.parseUserId(null));
    }

    @Test
    void readsOnlyPositiveTopicIds() {
        assertEquals(121, AdminController.parseTopicId("121"));
        assertBadRequest(() -> AdminController.parseTopicId("0"));
        assertBadRequest(() -> AdminController.parseTopicId("-5"));
        assertBadRequest(() -> AdminController.parseTopicId("99999999999"));
        assertBadRequest(() -> AdminController.parseTopicId("1;DROP TABLE topics"));
        assertBadRequest(() -> AdminController.parseTopicId(null));
    }

    @Test
    void userStatusFilterTakesOnlyKnownValues() {
        assertEquals(AdminRepository.UserStatus.ALL, userStatus(null));
        assertEquals(AdminRepository.UserStatus.ALL, userStatus(""));
        assertEquals(AdminRepository.UserStatus.ALL, userStatus("all"));
        assertEquals(AdminRepository.UserStatus.ACTIVE, userStatus("active"));
        assertEquals(AdminRepository.UserStatus.BANNED, userStatus("banned"));
        assertEquals(AdminRepository.UserStatus.ADMIN, userStatus("admin"));
        for (String bad : new String[]{"BANNED", "Banned", " banned", "deleted", "banned_at IS NULL", "1"}) {
            ApiException e = assertThrows(ApiException.class, () -> userStatus(bad));
            assertEquals(400, e.status(), bad);
            assertEquals("Status must be all, active, banned or admin.", e.getMessage(), bad);
        }
    }

    @Test
    void readingStatusFilterTakesOnlyKnownValues() {
        assertEquals(AdminRepository.ReadingStatus.ALL, readingStatus(null));
        assertEquals(AdminRepository.ReadingStatus.SHOWN, readingStatus("shown"));
        assertEquals(AdminRepository.ReadingStatus.HIDDEN, readingStatus("hidden"));
        assertEquals(AdminRepository.ReadingStatus.REFRESH, readingStatus("refresh"));
        assertEquals(AdminRepository.ReadingStatus.MISSING, readingStatus("missing"));
        // a user status isn't a reading status
        ApiException e = assertThrows(ApiException.class, () -> readingStatus("banned"));
        assertEquals("Status must be all, shown, hidden, refresh or missing.", e.getMessage());
    }

    @Test
    void readingSourceFilterTakesOnlyKnownSources() {
        assertNull(AdminController.parseSource(null));
        assertNull(AdminController.parseSource("all"));
        assertEquals(edu.cpsc488.brainfeed.reading.Source.ARXIV, AdminController.parseSource("arxiv"));
        assertEquals(edu.cpsc488.brainfeed.reading.Source.WIKIVERSITY, AdminController.parseSource("wikiversity"));
        ApiException e = assertThrows(ApiException.class, () -> AdminController.parseSource("en.wikipedia.org"));
        assertEquals(AdminController.BAD_READING_SOURCE, e.getMessage());
    }

    @Test
    void actionFilterTakesOnlyRealActions() {
        assertNull(AdminController.parseAction(null));
        assertNull(AdminController.parseAction(""));
        assertNull(AdminController.parseAction("all"));
        for (String action : AdminRepository.ACTIONS) {
            assertEquals(action, AdminController.parseAction(action));
        }
        for (String bad : new String[]{"ALL", "ban", "delete_user", "ban_user' OR '1'='1"}) {
            ApiException e = assertThrows(ApiException.class, () -> AdminController.parseAction(bad));
            assertEquals("Unknown action.", e.getMessage(), bad);
        }
    }

    @Test
    void topicFilterIsAnOptionalTopicId() {
        assertNull(AdminController.parseTopicFilter(null));
        assertNull(AdminController.parseTopicFilter(" "));
        assertEquals(7, AdminController.parseTopicFilter("7"));
        assertEquals(Integer.MAX_VALUE, AdminController.parseTopicFilter("2147483647"));
        for (String bad : new String[]{"0", "-1", "abc", "1.5", "+5", "2147483648", "1 OR 1=1"}) {
            assertBadRequest(() -> AdminController.parseTopicFilter(bad));
        }
    }

    private static AdminRepository.UserStatus userStatus(String value) {
        return AdminController.parseChoice(value, AdminRepository.UserStatus.class, AdminRepository.UserStatus.ALL,
                AdminController.BAD_USER_STATUS);
    }

    private static AdminRepository.ReadingStatus readingStatus(String value) {
        return AdminController.parseChoice(value, AdminRepository.ReadingStatus.class,
                AdminRepository.ReadingStatus.ALL, AdminController.BAD_READING_STATUS);
    }

    @Test
    void searchMatchesAnywhere() {
        assertEquals("%testuser%", AdminController.likePattern(" testuser "));
        assertEquals("%%", AdminController.likePattern(null));
        assertEquals("%%", AdminController.likePattern(""));
    }

    @Test
    void searchWildcardsAreTreatedAsPlainText() {
        // without escaping, searching "%" would match every user
        assertEquals("%\\%%", AdminController.likePattern("%"));
        assertEquals("%test\\_user%", AdminController.likePattern("test_user"));
        assertEquals("%a\\\\b%", AdminController.likePattern("a\\b"));
    }

    @Test
    void searchCantBeTooLong() {
        assertBadRequest(() -> AdminController.likePattern("a".repeat(101)));
    }

    @Test
    void securityLogLimitDefaultsTo100AndIsCappedAt500() {
        assertEquals(100, AdminController.parseLimit(null));
        assertEquals(100, AdminController.parseLimit(" "));
        assertEquals(25, AdminController.parseLimit("25"));
        assertEquals(500, AdminController.parseLimit("100000"));
    }

    @Test
    void securityLogLimitMustBeAPositiveWholeNumber() {
        for (String bad : new String[]{"0", "-3", "abc", "1.5", "000", "+5", "1e3", "NaN", "٥", "5 5"}) {
            ApiException e = assertThrows(ApiException.class, () -> AdminController.parseLimit(bad));
            assertEquals(400, e.status(), bad);
        }
    }

    @Test
    void securityLogLimitTooBigForANumberStillMeans500() {
        assertEquals(500, AdminController.parseLimit("99999999999999999999"));
        assertEquals(500, AdminController.parseLimit("9".repeat(200)));
    }

    @Test
    void securityLogLimitIgnoresLeadingZerosAndSpaces() {
        assertEquals(7, AdminController.parseLimit("007"));
        assertEquals(25, AdminController.parseLimit(" 25 "));
        assertEquals(1, AdminController.parseLimit("0000000000000000000000001"));
    }

    @Test
    void idsMustBePlainDigits() {
        // Java's parseInt would take all of these; none of them is in a link we make
        for (String bad : new String[]{"+5", "٥", "１", " 5", "5 ", "", "1.0", "1e3", "0x1F", "NaN", "Infinity"}) {
            assertBadRequest(() -> AdminController.parseUserId(bad));
            assertBadRequest(() -> AdminController.parseTopicId(bad));
        }
    }

    @Test
    void idsTooBigForTheirColumnAreA400() {
        assertBadRequest(() -> AdminController.parseUserId("99999999999999999999"));
        assertBadRequest(() -> AdminController.parseTopicId("2147483648"));
        assertEquals(2147483647, AdminController.parseTopicId("2147483647"));
    }

    @Test
    void aBadIdSaysWhichKindOfId() {
        ApiException user = assertThrows(ApiException.class, () -> AdminController.parseUserId("abc"));
        assertEquals("Invalid user id.", user.getMessage());
        ApiException topic = assertThrows(ApiException.class, () -> AdminController.parseTopicId("abc"));
        assertEquals("Invalid topic id.", topic.getMessage());
    }
}
