package edu.cpsc488.brainfeed.admin;

import edu.cpsc488.brainfeed.db.TestDatabase;
import edu.cpsc488.brainfeed.progress.LeaderboardRepository;
import edu.cpsc488.brainfeed.reading.Source;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// Reported quizzes and Quick read moderation, against the real test database (see TestDatabase).
class ModerationRepositoryTest {

    static final String VIDEO = "video000001";
    static final String OTHER = "video000002";

    AdminRepository admins;
    long admin;
    long user;

    /** One question; the answer is option 1. */
    static void addQuiz(String youtubeId) {
        TestDatabase.exec("""
                INSERT INTO video_study (youtube_id, summary, questions, model) VALUES (?, 'Plants make food.', CAST(? AS jsonb), 'test')
                """, youtubeId, """
                [{"question":"What do plants use?","options":["Sand","Sunlight","Salt","Rocks"],"answerIndex":1,"explanation":"Photosynthesis uses sunlight."}]
                """);
    }

    static void report(long userId, String youtubeId, String reason, String details) {
        TestDatabase.exec("INSERT INTO quiz_reports (user_id, youtube_id, reason, details) VALUES (?, ?, ?, ?)",
                userId, youtubeId, reason, details);
    }

    @BeforeEach
    void setUp() {
        admins = new AdminRepository(TestDatabase.get());
        TestDatabase.reset();
        admin = TestDatabase.addUser("testadmin");
        TestDatabase.makeAdmin(admin);
        user = TestDatabase.addUser("testuser");
        int math = TestDatabase.topicId("Math");
        TestDatabase.addVideo(VIDEO, math);
        TestDatabase.addVideo(OTHER, math);
        addQuiz(VIDEO);
        addQuiz(OTHER);
    }

    @Test
    void reportedQuizzesAreListedMostReportedFirstWithTheirAnswers() {
        long second = TestDatabase.addUser("seconduser");
        report(user, VIDEO, "wrong_answer", "The answer should be sand");
        report(second, VIDEO, "confusing", null);
        report(user, OTHER, "other", null);

        List<AdminRepository.QuizReport> found = admins.quizReports(50);
        assertEquals(List.of(VIDEO, OTHER), found.stream().map(AdminRepository.QuizReport::youtubeId).toList());
        AdminRepository.QuizReport top = found.get(0);
        assertEquals(2, top.reports());
        assertEquals("Video " + VIDEO, top.title());
        assertEquals(new AdminRepository.ReasonCounts(1, 1, 0, 0), top.reasons());
        assertEquals(List.of("The answer should be sand"), top.details());
        assertEquals("Plants make food.", top.summary());
        // admins see the answer key, unlike GET /study
        assertEquals(1, top.questions().get(0).answerIndex());
        assertEquals("Photosynthesis uses sunlight.", top.questions().get(0).explanation());
        assertEquals(List.of(), found.get(1).details());
    }

    @Test
    void videosWithoutReportsArentListed() {
        assertTrue(admins.quizReports(50).isEmpty());
    }

    @Test
    void theDatabaseRefusesBadReports() {
        assertThrows(RuntimeException.class, () -> report(user, VIDEO, "spam", null));
        assertThrows(RuntimeException.class, () -> report(user, VIDEO, "other", "two\nlines"));
        assertThrows(RuntimeException.class, () -> report(user, VIDEO, "other", "x".repeat(201)));
        // a video with no quiz can't be reported
        TestDatabase.addVideo("video000003", TestDatabase.topicId("Math"));
        assertThrows(RuntimeException.class, () -> report(user, "video000003", "other", null));
    }

    @Test
    void rewritingDeletesTheQuizAndItsReportsButKeepsThePoints() {
        report(user, VIDEO, "wrong_answer", null);
        TestDatabase.exec("INSERT INTO quiz_attempts (user_id, youtube_id, question_index, choice, correct, points) "
                + "VALUES (?, ?, 0, 1, true, 10)", user, VIDEO);
        TestDatabase.exec("INSERT INTO quiz_attempts (user_id, youtube_id, question_index, choice, correct, points) "
                + "VALUES (?, ?, 0, 2, false, 0)", admin, VIDEO);
        TestDatabase.exec("INSERT INTO missed_question_clears (user_id, youtube_id, question_index) VALUES (?, ?, 0)",
                admin, VIDEO);

        assertTrue(admins.rewriteQuiz(admin, "203.0.113.5", VIDEO, "Answer key is wrong"));

        assertEquals(0, TestDatabase.number("SELECT count(*) FROM video_study WHERE youtube_id = ?", VIDEO));
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM quiz_reports"));
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM missed_question_clears"));
        // the answers stay, detached from the quiz that's gone, with their points
        assertEquals(2, TestDatabase.number("SELECT count(*) FROM quiz_attempts WHERE youtube_id IS NULL"));
        LeaderboardRepository leaderboard = new LeaderboardRepository(TestDatabase.get());
        assertEquals(10, leaderboard.forUser(user, Instant.EPOCH, LocalDate.now()).orElseThrow().points());
        // the video itself stays in the feed, and the other quiz is untouched
        assertEquals(1, TestDatabase.number("SELECT count(*) FROM videos WHERE youtube_id = ?", VIDEO));
        assertEquals(1, TestDatabase.number("SELECT count(*) FROM video_study WHERE youtube_id = ?", OTHER));

        AdminRepository.AdminAction action = admins.recentActions(10).get(0);
        assertEquals("rewrite_quiz", action.action());
        assertEquals(VIDEO, action.target());
        assertEquals("Answer key is wrong", action.reason());
        assertEquals("testadmin", action.admin());
        assertEquals("203.0.113.5", action.ip());

        // nothing left to rewrite
        assertFalse(admins.rewriteQuiz(admin, null, VIDEO, "again"));
    }

    @Test
    void dismissingClearsTheReportsAndKeepsTheQuiz() {
        assertFalse(admins.dismissQuizReports(admin, null, VIDEO, "Looks right"));
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM admin_actions"));

        report(user, VIDEO, "wrong_answer", null);
        report(user, OTHER, "wrong_answer", null);
        assertTrue(admins.dismissQuizReports(admin, null, VIDEO, "Looks right"));
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM quiz_reports WHERE youtube_id = ?", VIDEO));
        assertEquals(1, TestDatabase.number("SELECT count(*) FROM quiz_reports WHERE youtube_id = ?", OTHER));
        assertEquals(1, TestDatabase.number("SELECT count(*) FROM video_study WHERE youtube_id = ?", VIDEO));
        AdminRepository.AdminAction action = admins.recentActions(10).get(0);
        assertEquals("dismiss_quiz_reports", action.action());
        assertEquals("Looks right", action.reason());
    }

    @Test
    void deletingAnAccountDeletesItsReports() {
        report(user, VIDEO, "wrong_answer", "wrong");
        TestDatabase.exec("DELETE FROM users WHERE id = ?", user);
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM quiz_reports"));
    }

    @Test
    void banningTheVideoDeletesItsReports() {
        report(user, VIDEO, "wrong_answer", null);
        admins.banVideo(admin, null, VIDEO, "spam");
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM quiz_reports"));
    }

    private void saveReading(int topicId, Long pageId, String title) {
        TestDatabase.exec("INSERT INTO topic_readings (topic_id, page_id, title, extract) VALUES (?, ?, ?, ?)",
                topicId, pageId, title, title == null ? null : "Opening text of " + title + ".");
    }

    @Test
    void readingsAreListedHiddenFirstThenByName() {
        int math = TestDatabase.topicId("Math");
        int algebra = TestDatabase.topicId("Algebra 2");
        int calculus = TestDatabase.topicId("Calculus");
        int space = TestDatabase.topicId("Space");
        saveReading(math, 1L, "Mathematics");
        saveReading(algebra, 2L, "Algebra");
        saveReading(calculus, null, null);
        // hidden before it was ever looked up
        TestDatabase.exec("UPDATE topics SET reading_hidden = true WHERE id = ?", space);

        // Space is hidden as a whole, so it's listed for every source; Wikipedia alone is the old list
        List<AdminRepository.AdminReading> all = admins.readings(AdminController.likePattern(""),
                AdminRepository.ReadingStatus.ALL, Source.WIKIPEDIA, 50);
        assertEquals(List.of("Space", "Algebra 2", "Calculus", "Math"),
                all.stream().map(AdminRepository.AdminReading::topic).toList());
        AdminRepository.AdminReading spaceRow = all.get(0);
        assertTrue(spaceRow.hidden());
        assertTrue(spaceRow.topicHidden());
        assertNull(spaceRow.fetchedAt());
        assertNull(spaceRow.readingId());
        AdminRepository.AdminReading algebraRow = all.get(1);
        assertEquals("Math", algebraRow.subject());
        assertEquals("Algebra", algebraRow.title());
        assertEquals("https://en.wikipedia.org/?curid=2", algebraRow.url());
        assertFalse(algebraRow.hidden());
        assertEquals("wikipedia", algebraRow.source());
        assertEquals("Wikipedia", algebraRow.sourceName());
        assertTrue(algebraRow.readingId() > 0);
        assertEquals(Source.values().length, admins.readings(AdminController.likePattern("Space"), 50).size());
        // no article fits
        assertNull(all.get(2).url());
        assertNull(all.get(2).title());

        assertEquals(List.of("Algebra 2"), admins.readings(AdminController.likePattern("alg"), 50).stream()
                .map(AdminRepository.AdminReading::topic).toList());
    }

    private List<String> readingTopics(String search, AdminRepository.ReadingStatus status) {
        return admins.readings(AdminController.likePattern(search), status, Source.WIKIPEDIA, 500).stream()
                .map(AdminRepository.AdminReading::topic).toList();
    }

    @Test
    void readingsFilterByStatus() {
        int math = TestDatabase.topicId("Math");
        int algebra = TestDatabase.topicId("Algebra 2");
        int calculus = TestDatabase.topicId("Calculus");
        int space = TestDatabase.topicId("Space");
        saveReading(math, 1L, "Mathematics");
        saveReading(algebra, 2L, "Algebra");
        saveReading(calculus, null, null);
        TestDatabase.exec("UPDATE topic_readings SET refresh_requested = true WHERE topic_id = ?", algebra);
        TestDatabase.exec("UPDATE topics SET reading_hidden = true WHERE id = ?", space);

        assertEquals(List.of("Space", "Algebra 2", "Calculus", "Math"), readingTopics("", AdminRepository.ReadingStatus.ALL));
        assertEquals(List.of("Algebra 2", "Math"), readingTopics("", AdminRepository.ReadingStatus.SHOWN));
        assertEquals(List.of("Space"), readingTopics("", AdminRepository.ReadingStatus.HIDDEN));
        assertEquals(List.of("Algebra 2"), readingTopics("", AdminRepository.ReadingStatus.REFRESH));
        // missing: looked up with nothing found, and topics never looked up at all
        List<String> missing = readingTopics("", AdminRepository.ReadingStatus.MISSING);
        assertTrue(missing.contains("Calculus"));
        assertTrue(missing.contains("Programming"), "a topic with no stored row yet");
        assertFalse(missing.contains("Math"));
        assertFalse(missing.contains("Space"), "hidden ones are under hidden");
        // the search and the filter both apply
        // Precalculus has never been looked up, Calculus found nothing
        assertEquals(List.of("Calculus", "Precalculus"), readingTopics("calc", AdminRepository.ReadingStatus.MISSING));
        assertTrue(readingTopics("calc", AdminRepository.ReadingStatus.SHOWN).isEmpty());
        assertEquals(List.of("Math"), readingTopics("math", AdminRepository.ReadingStatus.SHOWN));
    }

    @Test
    void refreshingMarksTheReadingDueAndLogsIt() {
        int math = TestDatabase.topicId("Math");
        assertFalse(admins.refreshReading(admin, null, math));
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM admin_actions"));

        saveReading(math, 1L, "Mathematics");
        assertTrue(admins.refreshReading(admin, "203.0.113.5", math));
        assertEquals(1, TestDatabase.number("SELECT count(*) FROM topic_readings WHERE refresh_requested"));
        assertTrue(admins.readings(AdminController.likePattern("Math"), 50).get(0).refreshRequested());
        AdminRepository.AdminAction action = admins.recentActions(10).get(0);
        assertEquals("refresh_reading", action.action());
        assertEquals("Math (#" + math + ")", action.target());
        assertNull(action.reason());
    }

    @Test
    void hidingAndUnhiding() {
        int math = TestDatabase.topicId("Math");
        assertFalse(admins.hideReading(admin, null, 999_999, "vandalized"));
        assertFalse(admins.unhideReading(admin, null, math));

        assertTrue(admins.hideReading(admin, null, math, "vandalized"));
        assertEquals(1, TestDatabase.number("SELECT count(*) FROM topics WHERE reading_hidden"));
        AdminRepository.AdminAction hide = admins.recentActions(10).get(0);
        assertEquals("hide_reading", hide.action());
        assertEquals("vandalized", hide.reason());

        assertTrue(admins.unhideReading(admin, null, math));
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM topics WHERE reading_hidden"));
        assertEquals("unhide_reading", admins.recentActions(10).get(0).action());
        assertFalse(admins.unhideReading(admin, null, math));
    }

    @Test
    void eachSourcesReadingCanBeRefreshedAndHiddenOnItsOwn() {
        int math = TestDatabase.topicId("Math");
        saveReading(math, 1L, "Mathematics");
        TestDatabase.exec("INSERT INTO topic_readings (topic_id, source, item_key, title, extract) VALUES (?, 'arxiv', '1312.3824', 'Spinors', 'An abstract.')", math);
        List<AdminRepository.AdminReading> rows = admins.readings(AdminController.likePattern("Math"), 50);
        assertEquals(List.of("wikipedia", "arxiv"), rows.stream().map(AdminRepository.AdminReading::source).toList());
        assertEquals("https://arxiv.org/abs/1312.3824", rows.get(1).url());
        assertEquals(List.of("arxiv"), admins.readings(AdminController.likePattern("Math"), AdminRepository.ReadingStatus.ALL,
                Source.ARXIV, 50).stream().map(AdminRepository.AdminReading::source).toList());

        // nothing stored from Wikibooks yet
        assertFalse(admins.hideReading(admin, null, math, Source.WIKIBOOKS, "wrong book"));
        assertFalse(admins.refreshReading(admin, null, math, Source.WIKIBOOKS));

        assertTrue(admins.hideReading(admin, null, math, Source.ARXIV, "too advanced"));
        assertEquals("Math (#" + math + ") - arXiv", admins.recentActions(10).get(0).target());
        rows = admins.readings(AdminController.likePattern("Math"), AdminRepository.ReadingStatus.HIDDEN, null, 50);
        assertEquals(1, rows.size());
        assertTrue(rows.get(0).hidden());
        assertFalse(rows.get(0).topicHidden());
        // the whole topic's unhide doesn't touch it, its own does
        assertFalse(admins.unhideReading(admin, null, math));
        assertTrue(admins.unhideReading(admin, null, math, Source.ARXIV));
        assertFalse(admins.unhideReading(admin, null, math, Source.ARXIV));

        assertTrue(admins.refreshReading(admin, null, math, Source.ARXIV));
        assertEquals(1, TestDatabase.number("SELECT count(*) FROM topic_readings WHERE refresh_requested AND source = 'arxiv'"));
        // without a source, every stored reading of the topic is refreshed
        assertTrue(admins.refreshReading(admin, null, math));
        assertEquals(2, TestDatabase.number("SELECT count(*) FROM topic_readings WHERE refresh_requested"));
    }

    static final String PICTURE_URL = "https://upload.wikimedia.org/wikipedia/commons/1/11/Chloroplast-new.jpg";

    /** A Wikipedia reading with a Commons picture, as the refresher would store it. */
    static void readingWithPicture(int topicId, String source, long pageId, String file) {
        TestDatabase.exec("""
                INSERT INTO topic_readings (topic_id, source, page_id, title, extract, image_url, image_width, image_height,
                                            image_license, image_artist, image_file)
                VALUES (?, ?, ?, 'Chloroplast', 'Chloroplasts make food.', ?, 748, 501, 'CC BY-SA 3.0', 'Test Artist', ?)
                """, topicId, source, pageId, PICTURE_URL, file);
    }

    static long pictures() {
        return TestDatabase.number("SELECT count(*) FROM topic_readings WHERE image_file IS NOT NULL");
    }

    @Test
    void adminsSeeTheReadingsPictureAndItsCredit() {
        int math = TestDatabase.topicId("Math");
        readingWithPicture(math, "wikipedia", 1, "Chloroplast-new.jpg");
        AdminRepository.AdminReading row = admins.readings(AdminController.likePattern("Math"), AdminRepository.ReadingStatus.ALL,
                Source.WIKIPEDIA, 50).get(0);
        assertEquals(PICTURE_URL, row.image().url());
        assertEquals("Test Artist", row.image().artist());
        assertEquals("CC BY-SA 3.0", row.image().license());
        assertEquals("https://commons.wikimedia.org/wiki/File:Chloroplast-new.jpg", row.image().filePage());
        // a reading with no picture has none
        saveReading(TestDatabase.topicId("Space"), 2L, "Outer space");
        assertNull(admins.readings(AdminController.likePattern("Space"), AdminRepository.ReadingStatus.ALL,
                Source.WIKIPEDIA, 50).get(0).image());
    }

    @Test
    void hidingAPictureTakesItOffEveryReadingWithThatFileAndBlocksIt() {
        int math = TestDatabase.topicId("Math");
        int algebra = TestDatabase.topicId("Algebra 2");
        readingWithPicture(math, "wikipedia", 1, "Chloroplast-new.jpg");
        readingWithPicture(algebra, "wikibooks", 2, "Chloroplast-new.jpg");
        readingWithPicture(algebra, "wikipedia", 3, "Leaf.jpg");

        // no picture there: nothing changes and nothing is logged
        assertFalse(admins.hidePicture(admin, null, math, Source.WIKIBOOKS, "Vandalized"));
        assertFalse(admins.hidePicture(admin, null, 999_999, Source.WIKIPEDIA, "Vandalized"));
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM admin_actions"));

        assertTrue(admins.hidePicture(admin, "203.0.113.5", math, Source.WIKIPEDIA, "Vandalized"));
        // gone from both readings that had it; the other picture and the readings themselves stay
        assertEquals(1, pictures());
        assertEquals(3, TestDatabase.number("SELECT count(*) FROM topic_readings WHERE title IS NOT NULL"));
        List<AdminRepository.BlockedPicture> blocked = admins.blockedPictures(50);
        assertEquals(1, blocked.size());
        assertEquals("Chloroplast-new.jpg", blocked.get(0).file());
        assertEquals("https://commons.wikimedia.org/wiki/File:Chloroplast-new.jpg", blocked.get(0).filePage());
        assertEquals("Math - Wikipedia", blocked.get(0).hiddenFrom());
        assertEquals("Vandalized", blocked.get(0).reason());
        assertEquals("testadmin", blocked.get(0).blockedBy());
        AdminRepository.AdminAction hide = admins.recentActions(10).get(0);
        assertEquals("hide_picture", hide.action());
        assertEquals("File:Chloroplast-new.jpg", hide.target());
        assertEquals("Vandalized", hide.reason());
        assertEquals("203.0.113.5", hide.ip());
        // already gone from this reading
        assertFalse(admins.hidePicture(admin, null, math, Source.WIKIPEDIA, "Again"));

        assertFalse(admins.allowPicture(admin, null, blocked.get(0).id() + 1000));
        assertTrue(admins.allowPicture(admin, null, blocked.get(0).id()));
        assertTrue(admins.blockedPictures(50).isEmpty());
        AdminRepository.AdminAction allow = admins.recentActions(10).get(0);
        assertEquals("allow_picture", allow.action());
        assertEquals("File:Chloroplast-new.jpg", allow.target());
        assertNull(allow.reason());
        assertFalse(admins.allowPicture(admin, null, blocked.get(0).id()));
        // allowing doesn't put it back by itself; the next lookup does
        assertEquals(1, pictures());
    }

    @Test
    void hidingTheSameFileAgainOnlyChangesTheReason() {
        int math = TestDatabase.topicId("Math");
        int algebra = TestDatabase.topicId("Algebra 2");
        readingWithPicture(math, "wikipedia", 1, "Chloroplast-new.jpg");
        assertTrue(admins.hidePicture(admin, null, math, Source.WIKIPEDIA, "Vandalized"));
        // stored in the moment before the block, say
        readingWithPicture(algebra, "wikipedia", 2, "Chloroplast-new.jpg");
        assertTrue(admins.hidePicture(admin, null, algebra, Source.WIKIPEDIA, "Still vandalized"));
        List<AdminRepository.BlockedPicture> blocked = admins.blockedPictures(50);
        assertEquals(1, blocked.size());
        assertEquals("Still vandalized", blocked.get(0).reason());
        assertEquals(0, pictures());
    }

    @Test
    void aLongFileNameIsCutToFitTheLog() {
        assertEquals("File:Leaf.jpg", AdminRepository.pictureTarget("Leaf.jpg"));
        String target = AdminRepository.pictureTarget("A".repeat(200) + ".jpg");
        assertEquals(100, target.length());
        assertTrue(target.endsWith("…"));
    }

    @Test
    void aDeletedAdminsBlocksStay() {
        int math = TestDatabase.topicId("Math");
        long other = TestDatabase.addUser("otheradmin");
        TestDatabase.makeAdmin(other);
        readingWithPicture(math, "wikipedia", 1, "Chloroplast-new.jpg");
        assertTrue(admins.hidePicture(other, null, math, Source.WIKIPEDIA, "Vandalized"));
        TestDatabase.exec("DELETE FROM users WHERE id = ?", other);
        List<AdminRepository.BlockedPicture> blocked = admins.blockedPictures(50);
        assertEquals(1, blocked.size());
        assertNull(blocked.get(0).blockedBy());
    }
}
