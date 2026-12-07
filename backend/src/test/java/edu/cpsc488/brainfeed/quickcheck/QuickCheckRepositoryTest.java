package edu.cpsc488.brainfeed.quickcheck;

import edu.cpsc488.brainfeed.db.TestDatabase;
import edu.cpsc488.brainfeed.goal.LearningActions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// Runs against the real test database (see TestDatabase).
class QuickCheckRepositoryTest {

    static final String TEXT = "Some opening text from the article that is long enough to ask a question or two about.";

    QuickCheckRepository repository;
    int space;
    int math;

    @BeforeEach
    void setUp() {
        repository = new QuickCheckRepository(TestDatabase.get());
        TestDatabase.reset();
        space = TestDatabase.topicId("Space");
        math = TestDatabase.topicId("Math");
    }

    /** `count` different questions; question i's answer is option i % 4. */
    static List<QuickCheckParser.Question> questions(int count) {
        List<QuickCheckParser.Question> questions = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            questions.add(new QuickCheckParser.Question("Question " + i + "?",
                    List.of("Alpha " + i, "Beta " + i, "Gamma " + i, "Delta " + i), i % 4, "Because " + i + "."));
        }
        return questions;
    }

    /** Adds the topic's reading from one source, titled "Outer space", and returns its id. */
    static long addReading(int topicId, String source) {
        return "arxiv".equals(source)
                ? TestDatabase.number("INSERT INTO topic_readings (topic_id, source, item_key, title, extract) "
                        + "VALUES (?, 'arxiv', '2301.01234', 'Outer space', ?) RETURNING id", topicId, TEXT)
                : TestDatabase.number("INSERT INTO topic_readings (topic_id, source, page_id, title, extract) "
                        + "VALUES (?, ?, 1, 'Outer space', ?) RETURNING id", topicId, source, TEXT);
    }

    long readingWithQuestions(int topicId, String source, int count) {
        long reading = addReading(topicId, source);
        assertTrue(repository.save(reading, "Outer space", questions(count), "gemma4:e4b"));
        return reading;
    }

    List<Long> feedIds(Long userId) {
        return repository.forTopics(List.of(space), userId, 1, 20).stream().map(QuickCheckRepository.FeedCheck::id).toList();
    }

    long checkId(long reading, int position) {
        return TestDatabase.number("SELECT q.id FROM quick_checks q JOIN quick_check_sets s ON s.id = q.set_id "
                + "WHERE s.reading_id = ? AND q.position = ?", reading, position);
    }

    @Test
    void aSavedSetIsShownOneQuestionPerReadingWithoutAnswers() {
        readingWithQuestions(space, "wikipedia", 3);
        readingWithQuestions(space, "wikibooks", 2);
        assertEquals(2, repository.writtenInLastDay());
        List<QuickCheckRepository.FeedCheck> checks = repository.forTopics(List.of(space), null, 1, 20);
        // one from each reading, so the feed's cards aren't all about one page
        assertEquals(2, checks.size());
        QuickCheckRepository.FeedCheck check = checks.stream().filter(c -> c.source().equals("wikibooks")).findFirst().orElseThrow();
        assertEquals("Wikibooks", check.sourceName());
        assertEquals("Space", check.topicName());
        assertEquals("Outer space", check.title());
        assertEquals(4, check.options().size());
        assertTrue(check.url().startsWith("https://en.wikibooks.org/"));
        assertEquals("CC BY-SA 4.0", check.license());
        // the record has no place for an answer or explanation
        assertEquals(11, QuickCheckRepository.FeedCheck.class.getRecordComponents().length);
    }

    @Test
    void theSameSeedGivesTheSameOrder() {
        for (String source : List.of("wikipedia", "wikibooks", "wikiversity", "arxiv")) {
            readingWithQuestions(space, source, 3);
        }
        assertEquals(feedIds(null), feedIds(null));
        assertEquals(4, feedIds(null).size());
        assertEquals(2, repository.forTopics(List.of(space), null, 1, 2).size());
    }

    @Test
    void subTopicsCountAndOtherTopicsDont() {
        readingWithQuestions(TestDatabase.topicId("Algebra 2"), "wikipedia", 2);
        assertEquals(1, repository.forTopics(List.of(math), null, 1, 20).size());
        assertEquals(0, feedIds(null).size());
    }

    @Test
    void hiddenStaleOrOldPromptSetsArentShownOrAnswerable() {
        long reading = readingWithQuestions(space, "wikipedia", 2);
        long check = checkId(reading, 0);
        assertTrue(repository.findShown(check).isPresent());

        TestDatabase.exec("UPDATE topic_readings SET hidden = true WHERE id = ?", reading);
        assertTrue(feedIds(null).isEmpty());
        assertTrue(repository.findShown(check).isEmpty());
        TestDatabase.exec("UPDATE topic_readings SET hidden = false WHERE id = ?", reading);

        TestDatabase.exec("UPDATE topics SET reading_hidden = true WHERE id = ?", space);
        assertTrue(repository.findShown(check).isEmpty());
        TestDatabase.exec("UPDATE topics SET reading_hidden = false WHERE id = ?", space);

        // a refresh put another page in the row: the old questions are stale and due again
        TestDatabase.exec("UPDATE topic_readings SET title = 'Interstellar medium' WHERE id = ?", reading);
        assertTrue(feedIds(null).isEmpty());
        assertTrue(repository.findShown(check).isEmpty());
        assertEquals(List.of(reading), repository.due(10).stream().map(QuickCheckRepository.ReadingToWrite::readingId).toList());
        TestDatabase.exec("UPDATE topic_readings SET title = 'Outer space' WHERE id = ?", reading);
        assertTrue(repository.findShown(check).isPresent());
        assertTrue(repository.due(10).isEmpty());
        assertTrue(repository.findShown(999_999_999L).isEmpty());
    }

    @Test
    void dueListsReadingsWithoutQuestionsPickedTopicsFirst() {
        long mathReading = addReading(math, "wikipedia");
        long spaceReading = addReading(space, "wikipedia");
        long user = TestDatabase.addUser("testuser");
        TestDatabase.exec("INSERT INTO user_interests (user_id, topic_id) VALUES (?, ?)", user, space);
        List<QuickCheckRepository.ReadingToWrite> due = repository.due(10);
        assertEquals(List.of(spaceReading, mathReading), due.stream().map(QuickCheckRepository.ReadingToWrite::readingId).toList());
        assertEquals("Wikipedia", due.get(0).sourceName());
        assertEquals(TEXT, due.get(0).text());
        assertTrue(repository.save(spaceReading, "Outer space", questions(2), "m"));
        assertEquals(List.of(mathReading), repository.due(10).stream().map(QuickCheckRepository.ReadingToWrite::readingId).toList());
    }

    @Test
    void aReadingOnlyEverHasOneCurrentSet() {
        long reading = readingWithQuestions(space, "wikipedia", 2);
        assertFalse(repository.save(reading, "Outer space", questions(3), "m"));
        assertEquals(2, TestDatabase.number("SELECT count(*) FROM quick_checks"));
    }

    @Test
    void nothingIsSavedForAReadingThatsGoneOrWasRefreshedMeanwhile() {
        assertFalse(repository.save(999_999_999L, "Outer space", questions(2), "m"));
        long reading = addReading(space, "wikipedia");
        TestDatabase.exec("UPDATE topic_readings SET title = 'Interstellar medium' WHERE id = ?", reading);
        assertFalse(repository.save(reading, "Outer space", questions(2), "m"));
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM quick_checks"));
    }

    @Test
    void aStaleSetIsReplacedWithEveryonesAnswers() {
        long reading = readingWithQuestions(space, "wikipedia", 2);
        long user = TestDatabase.addUser("testuser");
        repository.recordAnswer(user, checkId(reading, 0), 1, false);
        TestDatabase.exec("UPDATE topic_readings SET title = 'Interstellar medium' WHERE id = ?", reading);
        assertTrue(repository.save(reading, "Interstellar medium", questions(3), "m"));
        assertEquals(3, TestDatabase.number("SELECT count(*) FROM quick_checks"));
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM quick_check_answers"));
    }

    @Test
    void anOlderPromptsSetIsReplaced() {
        long reading = readingWithQuestions(space, "wikipedia", 2);
        long check = checkId(reading, 0);
        // as if the prompt had moved on a version since
        QuickCheckRepository newer = new QuickCheckRepository(TestDatabase.get(), QuickCheckPrompt.VERSION + 1);
        assertTrue(newer.forTopics(List.of(space), null, 1, 20).isEmpty());
        assertTrue(newer.findShown(check).isEmpty());
        assertEquals(1, newer.due(10).size());
        assertTrue(newer.save(reading, "Outer space", questions(3), "m"));
        assertEquals(3, TestDatabase.number("SELECT count(*) FROM quick_checks"));
        assertEquals(QuickCheckPrompt.VERSION + 1, TestDatabase.number("SELECT prompt_version FROM quick_check_sets"));
        assertTrue(newer.due(10).isEmpty());
    }

    @Test
    void answeredQuestionsLeaveThatUsersFeedOnly() {
        long reading = readingWithQuestions(space, "wikipedia", 2);
        long user = TestDatabase.addUser("testuser");
        long other = TestDatabase.addUser("otheruser");
        long first = feedIds(user).get(0);
        assertTrue(repository.recordAnswer(user, first, 0, false));
        // the reading's other question takes its place
        List<Long> after = feedIds(user);
        assertEquals(1, after.size());
        assertFalse(after.contains(first));
        // someone else and guests still get one of the reading's questions
        assertEquals(1, feedIds(other).size());
        assertEquals(1, feedIds(null).size());

        repository.recordAnswer(user, after.get(0), 0, false);
        assertTrue(feedIds(user).isEmpty());
        // a month later they come back
        TestDatabase.exec("UPDATE quick_check_answers SET answered_at = answered_at - interval '31 days', "
                + "last_answered_at = last_answered_at - interval '31 days' WHERE user_id = ?", user);
        assertEquals(1, feedIds(user).size());
        assertEquals(reading, TestDatabase.number("SELECT reading_id FROM quick_check_sets"));
    }

    @Test
    void onlyTheFirstAnswerIsKept() {
        long reading = readingWithQuestions(space, "wikipedia", 2);
        long user = TestDatabase.addUser("testuser");
        long check = checkId(reading, 0);
        assertTrue(repository.recordAnswer(user, check, 2, false));
        assertFalse(repository.recordAnswer(user, check, 0, true));
        assertEquals(1, TestDatabase.number("SELECT count(*) FROM quick_check_answers"));
        assertEquals(2, TestDatabase.number("SELECT choice FROM quick_check_answers"));
        assertEquals("false", TestDatabase.text("SELECT correct::text FROM quick_check_answers"));
        // nothing is saved for a question that doesn't exist
        assertFalse(repository.recordAnswer(user, 999_999_999L, 0, true));
    }

    @Test
    void aRightFirstAnswerCountsTowardTheGoalOnceEver() throws Exception {
        long reading = readingWithQuestions(space, "wikipedia", 2);
        long user = TestDatabase.addUser("testuser");
        long check = checkId(reading, 0);
        // 20 copies of one right answer at once: one row, one action
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<Boolean>> results = new ArrayList<>();
            for (int i = 0; i < 20; i++) {
                results.add(pool.submit(() -> repository.recordAnswer(user, check, 0, true)));
            }
            int firsts = 0;
            for (Future<Boolean> result : results) {
                firsts += result.get() ? 1 : 0;
            }
            assertEquals(1, firsts);
        } finally {
            pool.shutdown();
        }
        assertEquals(1, actionsToday(user));
        // a wrong first answer never counts, and a later right one doesn't either
        long second = checkId(reading, 1);
        repository.recordAnswer(user, second, 3, false);
        repository.recordAnswer(user, second, 1, true);
        assertEquals(1, actionsToday(user));
        // and it doesn't touch points or the leaderboard
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM quiz_attempts"));
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM quiz_streaks"));
    }

    private int actionsToday(long user) throws SQLException {
        try (Connection conn = TestDatabase.get().getConnection()) {
            return LearningActions.count(conn, user, LocalDate.now(ZoneOffset.UTC));
        }
    }

    @Test
    void deletingTheAccountOrTheReadingDeletesTheAnswers() {
        long reading = readingWithQuestions(space, "wikipedia", 2);
        long user = TestDatabase.addUser("testuser");
        long other = TestDatabase.addUser("otheruser");
        repository.recordAnswer(user, checkId(reading, 0), 0, true);
        repository.recordAnswer(other, checkId(reading, 0), 0, true);
        TestDatabase.exec("DELETE FROM users WHERE id = ?", user);
        assertEquals(1, TestDatabase.number("SELECT count(*) FROM quick_check_answers"));
        TestDatabase.exec("DELETE FROM topic_readings WHERE id = ?", reading);
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM quick_check_answers"));
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM quick_check_sets"));
    }

    @Test
    void theDatabaseRefusesBadRows() {
        long reading = readingWithQuestions(space, "wikipedia", 2);
        long set = TestDatabase.number("SELECT id FROM quick_check_sets WHERE reading_id = ?", reading);
        String insert = "INSERT INTO quick_checks (set_id, position, question, option_0, option_1, option_2, option_3, "
                + "answer_index, explanation) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)";
        // two options the same
        assertThrows(RuntimeException.class, () -> TestDatabase.exec(insert, set, 2, "Q?", "A", "a", "C", "D", 0, "E."));
        // an answer that isn't one of the four
        assertThrows(RuntimeException.class, () -> TestDatabase.exec(insert, set, 2, "Q?", "A", "B", "C", "D", 4, "E."));
        // a fourth question
        assertThrows(RuntimeException.class, () -> TestDatabase.exec(insert, set, 3, "Q?", "A", "B", "C", "D", 0, "E."));
        // a control character
        assertThrows(RuntimeException.class, () -> TestDatabase.exec(insert, set, 2, "Q\n?", "A", "B", "C", "D", 0, "E."));
        // too long
        assertThrows(RuntimeException.class, () -> TestDatabase.exec(insert, set, 2, "Q?", "x".repeat(201), "B", "C", "D", 0, "E."));
        long user = TestDatabase.addUser("testuser");
        assertThrows(RuntimeException.class, () -> TestDatabase.exec(
                "INSERT INTO quick_check_answers (user_id, check_id, choice, correct) VALUES (?, ?, 4, false)",
                user, checkId(reading, 0)));
        assertEquals(2, TestDatabase.number("SELECT count(*) FROM quick_checks"));
    }

    @Test
    void adminsSeeSetsWithAnswersAndCanRewriteOne() {
        long reading = readingWithQuestions(space, "wikibooks", 3);
        long admin = TestDatabase.addUser("testadmin");
        long user = TestDatabase.addUser("testuser");
        repository.recordAnswer(user, checkId(reading, 0), 0, true);
        List<QuickCheckRepository.AdminSet> sets = repository.adminList("%outer%", 50);
        assertEquals(1, sets.size());
        QuickCheckRepository.AdminSet set = sets.get(0);
        assertEquals(reading, set.readingId());
        assertEquals("Wikibooks", set.sourceName());
        assertEquals(1, set.answeredBy());
        assertEquals(3, set.questions().size());
        assertEquals(1, set.questions().get(1).answerIndex());
        assertEquals("Because 1.", set.questions().get(1).explanation());
        assertTrue(repository.adminList("%nothing%", 50).isEmpty());

        assertTrue(repository.rewrite(admin, "203.0.113.9", set.id(), "Wrong answer key"));
        assertFalse(repository.rewrite(admin, "203.0.113.9", set.id(), "Wrong answer key"));
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM quick_check_answers"));
        assertEquals("Outer space (#" + set.id() + ")",
                TestDatabase.text("SELECT target FROM admin_actions WHERE action = 'rewrite_quick_checks'"));
        assertEquals(1, repository.due(10).size());
    }

    @Test
    void aLongTitleIsCutToFitTheAdminLog() {
        String target = QuickCheckRepository.target(12, "x".repeat(300));
        assertEquals(QuickCheckRepository.MAX_TARGET, target.length());
        assertTrue(target.endsWith("… (#12)"));
    }
}
