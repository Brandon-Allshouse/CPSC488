package edu.cpsc488.brainfeed.study;

import edu.cpsc488.brainfeed.db.TestDatabase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

// Removing quizzes saved with LaTeX, against the real test database (see TestDatabase).
class LatexCleanupTest {

    StudyRepository repository;
    LatexCleanup cleanup;

    @BeforeEach
    void setUp() {
        TestDatabase.reset();
        repository = new StudyRepository(TestDatabase.get());
        cleanup = new LatexCleanup(repository);
        int math = TestDatabase.topicId("Math");
        for (int i = 1; i <= 5; i++) {
            TestDatabase.addVideo("video00000" + i, math);
        }
    }

    /** Saves a one-question quiz the way old rows were saved, before the parser checked for LaTeX. */
    void save(String youtubeId, String summary, String question, List<String> options, String explanation) {
        repository.save(youtubeId, new StudyMaterial(summary, List.of(
                new StudyMaterial.Question(question, options, 0, explanation))), "gemma4:e4b");
    }

    static final List<String> PLAIN = List.of("x+3", "x", "sqrt(x)", "3");

    @Test
    void removesOnlyTheQuizzesWithLatexAnywhereInThem() {
        save("video000001", "The derivative of $\\frac{1}{x}$ is negative.", "Which rule?", PLAIN, "Power rule.");
        save("video000002", "Inner functions.", "In $\\sqrt{x+3}$, what is inside?", PLAIN, "The x+3.");
        save("video000003", "Inner functions.", "What is inside sqrt(x+3)?", List.of("$x+3$", "$\\sqrt{x}$", "x", "3"), "It's x+3.");
        save("video000004", "Trig.", "Which identity?", PLAIN, "Because \\sin^2 + \\cos^2 = 1.");
        // plain math and dollar amounts are fine
        save("video000005", "A $5 book and a $10 pen cost $15. Area is x^2.", "What is sqrt(9)?", PLAIN, "It's 3.");

        assertEquals(4, cleanup.removeOld());
        assertEquals(1, TestDatabase.number("SELECT count(*) FROM video_study"));
        assertEquals("video000005", TestDatabase.text("SELECT youtube_id FROM video_study"));
        // a second run finds nothing more
        assertEquals(0, cleanup.removeOld());
    }

    @Test
    void pointsAlreadyEarnedStay() {
        save("video000001", "About $\\frac{1}{2}$.", "Half of 1?", PLAIN, "One half.");
        long user = TestDatabase.addUser("testuser");
        TestDatabase.exec("""
                INSERT INTO quiz_attempts (user_id, youtube_id, question_index, choice, correct, points)
                VALUES (?, 'video000001', 0, 0, true, 10)""", user);

        assertEquals(1, cleanup.removeOld());
        assertEquals(10, TestDatabase.number("SELECT sum(points) FROM quiz_attempts WHERE user_id = ?", user));
        // the answer is no longer tied to a quiz, so the new one can be answered
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM quiz_attempts WHERE youtube_id IS NOT NULL"));
    }

    @Test
    void aQuizWrittenAgainAfterTheCheckIsNotDeleted() {
        save("video000001", "About $\\frac{1}{2}$.", "Half of 1?", PLAIN, "One half.");
        List<StudyRepository.Saved> found = repository.findSaved(StudyParser::hasLatex);
        assertEquals(1, found.size());

        // someone opened the video and it was rewritten in between
        TestDatabase.exec("DELETE FROM video_study");
        save("video000001", "About one half.", "Half of 1?", PLAIN, "One half.");
        TestDatabase.exec("UPDATE video_study SET created_at = created_at + interval '1 second'");

        assertEquals(0, repository.deleteSaved(found));
        assertEquals(1, TestDatabase.number("SELECT count(*) FROM video_study"));
    }

    @Test
    void anUnreadableRowIsSkippedAndTheRestAreStillChecked() {
        // a question with no options, and one that isn't an object at all
        TestDatabase.exec("""
                INSERT INTO video_study (youtube_id, summary, questions, model)
                VALUES ('video000001', 'Odd row.', '[{"question": "No options?"}]', 'gemma4:e4b'),
                       ('video000002', 'Odd row.', '[1]', 'gemma4:e4b')""");
        save("video000003", "About $\\frac{1}{2}$.", "Half of 1?", PLAIN, "One half.");

        assertEquals(1, cleanup.removeOld());
        assertEquals(2, TestDatabase.number("SELECT count(*) FROM video_study"));
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM video_study WHERE youtube_id = 'video000003'"));
    }

    @Test
    void nothingSavedIsNothingToDo() {
        assertEquals(0, cleanup.removeOld());
    }

    @Test
    void aFailedRunIsLoggedNotThrown() {
        // no database at all: the startup thread must carry on
        LatexCleanup broken = new LatexCleanup(new StudyRepository(null));
        assertDoesNotThrow(broken::run);
    }

    @Test
    void theRuleMatchesTheParsers() {
        assertTrue(StudyParser.hasLatex("$\\frac{1}{2}$"));
        assertTrue(StudyParser.hasLatex("Use \\sqrt here"));
        assertTrue(StudyParser.hasLatex("$x^{2}$"));
        assertEquals(false, StudyParser.hasLatex("$5 and $10"));
        assertEquals(false, StudyParser.hasLatex("x^2 + sqrt(x+3)"));
        assertEquals(false, StudyParser.hasLatex((String) null));
    }
}
