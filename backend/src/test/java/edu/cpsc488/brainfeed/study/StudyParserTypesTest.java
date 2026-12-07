package edu.cpsc488.brainfeed.study;

import edu.cpsc488.brainfeed.study.StudyMaterial.Question;
import edu.cpsc488.brainfeed.study.StudyMaterial.Type;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

// True/false and fill-in-the-blank questions, and the extra quality checks on every kind.
class StudyParserTypesTest {

    private static final String TRUE_FALSE = """
            {"type": "true_false", "question": "Which is true?",
             "options": ["Mitochondria make most of a cell's energy.", "Mitochondria store a cell's DNA."],
             "explanation": "Mitochondria make ATP.",
             "answer": "Mitochondria make most of a cell's energy."}""";

    private static final String FILL_BLANK = """
            {"type": "fill_blank", "question": "Plants make sugar from light by ___.",
             "options": ["photosynthesis", "respiration", "digestion", "osmosis"],
             "explanation": "Photosynthesis turns light into sugar.",
             "answer": "photosynthesis"}""";

    // Multiple-choice questions on different facts, to fill a quiz to 3.
    private static String choice(int n) {
        return """
                {"type": "multiple_choice", "question": "Question %1$d: what does a derivative measure?",
                 "options": ["Total change", "Rate at instant %1$d", "Average change", "Area under a curve"],
                 "explanation": "A derivative is the instantaneous rate of change.",
                 "answer": "Rate at instant %1$d"}""".formatted(n);
    }

    private static String reply(String... questions) {
        return "{\"summary\": \"Cells and plants.\", \"questions\": [" + String.join(",", questions) + "]}";
    }

    // Parses the question with three good multiple-choice ones after it and returns it, or null if dropped.
    private static Question first(String question) {
        List<Question> questions = StudyParser.parse(reply(question, choice(1), choice(2), choice(3)), new Random(1))
                .orElseThrow().questions();
        return questions.size() == 4 ? questions.get(0) : null;
    }

    @Test
    void readsATrueFalseQuestionAsAStatementWithTrueAndFalse() {
        Question q = first(TRUE_FALSE);
        assertEquals(Type.TRUE_FALSE, q.type());
        assertEquals(List.of("True", "False"), q.options());
        boolean showsTrue = q.question().equals("Mitochondria make most of a cell's energy.");
        boolean showsFalse = q.question().equals("Mitochondria store a cell's DNA.");
        assertTrue(showsTrue || showsFalse);
        assertEquals(showsTrue ? 0 : 1, q.answerIndex());
    }

    @Test
    void theAnswerCanBeEitherStatement() {
        String falseFirst = TRUE_FALSE.replace("\"answer\": \"Mitochondria make most of a cell's energy.\"",
                "\"answer\": \"Mitochondria store a cell's DNA.\"");
        Question q = first(falseFirst);
        // the statement the model marked true is answered True, whichever place it was in
        assertEquals(q.question().equals("Mitochondria store a cell's DNA.") ? 0 : 1, q.answerIndex());
    }

    @Test
    void trueFalseQuestionsShowTheFalseStatementAboutHalfTheTime() {
        int shownFalse = 0;
        Random random = new Random(42);
        for (int i = 0; i < 200; i++) {
            Question q = StudyParser.parse(reply(TRUE_FALSE, choice(1), choice(2)), random).orElseThrow()
                    .questions().get(0);
            shownFalse += q.answerIndex();
        }
        assertTrue(shownFalse > 60 && shownFalse < 140, "shown false " + shownFalse + " of 200");
    }

    @Test
    void aQuizWithTwoTrueFalseQuestionsHasOneOfEach() {
        String other = """
                {"type": "true_false", "question": "Which is true?",
                 "options": ["Ribosomes build proteins.", "Ribosomes build cell walls."],
                 "explanation": "Ribosomes make proteins.", "answer": "Ribosomes build proteins."}""";
        for (int seed = 0; seed < 20; seed++) {
            List<Question> questions = StudyParser.parse(reply(TRUE_FALSE, other, choice(1)), new Random(seed))
                    .orElseThrow().questions();
            assertEquals(1, questions.get(0).answerIndex() + questions.get(1).answerIndex());
        }
    }

    @Test
    void truthsAreHalfAndHalf() {
        List<Boolean> four = StudyParser.truths(4, new Random(3));
        assertEquals(2, four.stream().filter(b -> b).count());
        assertEquals(1, StudyParser.truths(1, new Random(3)).size());
        assertTrue(StudyParser.truths(0, new Random(3)).isEmpty());
    }

    @Test
    void dropsATrueFalseQuestionWrittenAsAQuestion() {
        assertEquals(null, first(TRUE_FALSE.replace("Mitochondria store a cell's DNA.", "Do mitochondria store DNA?")));
        assertEquals(null, first(TRUE_FALSE.replace("Mitochondria store a cell's DNA.", "Is DNA stored in mitochondria")));
    }

    @Test
    void dropsATrueFalseStatementOfTwoSentences() {
        assertEquals(null, first(TRUE_FALSE.replace("Mitochondria store a cell's DNA.",
                "Mitochondria store genes. They also make energy.")));
    }

    @Test
    void dropsTrueFalseOptionsThatAreJustLabels() {
        // gemma4 once put the statement in "question" and "Which is true", "Which is false" as options
        String labels = """
                {"type": "true_false", "question": "The rate of change is the derivative of position.",
                 "options": ["Which is true", "Which is false"], "explanation": "It is.", "answer": "Which is true"}""";
        assertEquals(null, first(labels));
    }

    @Test
    void dropsTrueFalseWithTheWrongNumberOfOptionsOrTwoAlikeOrNoMatch() {
        assertEquals(null, first(TRUE_FALSE.replace("\"Mitochondria store a cell's DNA.\"]",
                "\"Mitochondria store a cell's DNA.\", \"Mitochondria are green.\"]")));
        assertEquals(null, first(TRUE_FALSE.replace("Mitochondria store a cell's DNA.",
                "mitochondria make most of a cells energy")));
        assertEquals(null, first(TRUE_FALSE.replace("\"answer\": \"Mitochondria make most of a cell's energy.\"",
                "\"answer\": \"True\"")));
    }

    @Test
    void statementsAndQuestionsAreToldApart() {
        assertTrue(StudyParser.isStatement("The U.S. Army was founded in 1775."));
        assertTrue(StudyParser.isStatement("Dr. Smith discovered penicillin."));
        assertTrue(StudyParser.isStatement("Isaac Newton wrote the Principia."));
        assertFalse(StudyParser.isStatement("What is a cell"));
        assertFalse(StudyParser.isStatement("True or false: cells divide."));
        assertFalse(StudyParser.isStatement("Cells divide. Then they grow."));
        assertFalse(StudyParser.isStatement("Too short."));
        assertFalse(StudyParser.isStatement("Cells divide by ____ every day."));
    }

    @Test
    void readsAFillInTheBlankQuestionWithOneBlank() {
        Question q = first(FILL_BLANK);
        assertEquals(Type.FILL_BLANK, q.type());
        // any run of underscores becomes our ____
        assertEquals("Plants make sugar from light by ____.", q.question());
        assertEquals("photosynthesis", q.options().get(q.answerIndex()));
    }

    @Test
    void dropsAFillInTheBlankWithoutExactlyOneBlank() {
        assertEquals(null, first(FILL_BLANK.replace("by ___.", "by photosynthesis-like means.")));
        assertEquals(null, first(FILL_BLANK.replace("Plants make", "____ make")));
    }

    @Test
    void dropsAFillInTheBlankWhoseAnswerIsAlreadyInTheSentence() {
        assertEquals(null, first(FILL_BLANK.replace("Plants make sugar from light by ___.",
                "In photosynthesis, plants make sugar from light by ___.")));
    }

    @Test
    void dropsAFillInTheBlankWithLongOrAlikeOptions() {
        assertEquals(null, first(FILL_BLANK.replace("\"osmosis\"",
                "\"a long process that happens in the roots of most plants\"")));
        assertEquals(null, first(FILL_BLANK.replace("\"osmosis\"", "\"Photosynthesis.\"")));
        assertEquals(null, first(FILL_BLANK.replace("\"options\": [", "\"options\": [\"extra\", ")));
    }

    @Test
    void aFormulaCountsAsAShortTerm() {
        String formula = """
                {"type": "fill_blank", "question": "Vertex form is written ____ for numbers a, h and k.",
                 "options": ["y = a(x - h)^2 + k", "y = mx + b", "y = ax^2 + bx + c", "x = ay + b"],
                 "explanation": "That is vertex form.", "answer": "y = a(x - h)^2 + k"}""";
        assertEquals(Type.FILL_BLANK, first(formula).type());
    }

    @Test
    void anUnknownTypeIsDroppedAndAMissingOneIsMultipleChoice() {
        assertEquals(null, first(choice(7).replace("multiple_choice", "essay")));
        Question untyped = first(choice(7).replace("\"type\": \"multiple_choice\",", ""));
        assertEquals(Type.MULTIPLE_CHOICE, untyped.type());
    }

    @Test
    void dropsAMultipleChoiceQuestionThatGivesAwayItsAnswer() {
        String giveaway = """
                {"type": "multiple_choice", "question": "Which organelle, the mitochondria, makes energy?",
                 "options": ["Mitochondria", "Nucleus", "Ribosome", "Golgi body"],
                 "explanation": "Mitochondria make ATP.", "answer": "Mitochondria"}""";
        assertEquals(null, first(giveaway));
    }

    @Test
    void aShortMathAnswerInTheQuestionIsFine() {
        String math = """
                {"type": "multiple_choice", "question": "If 2x = 4, what is x?",
                 "options": ["1", "2", "3", "4"], "explanation": "4 / 2 = 2.", "answer": "2"}""";
        assertEquals(1, first(math).answerIndex());
    }

    @Test
    void dropsNearDuplicateOptions() {
        assertEquals(null, first(choice(7).replace("\"Total change\"", "\"The average change\"")));
        assertEquals(null, first(choice(7).replace("\"Area under a curve\"", "\"Average changes\"")));
        assertEquals("cell membrane", StudyParser.nearKey("The cell membranes."));
    }

    @Test
    void shufflingLeavesTrueFalseInItsOrder() {
        Question tf = new Question("Cells divide.", StudyMaterial.TRUE_FALSE, 1, "They do.", Type.TRUE_FALSE);
        Question blank = new Question("Cells ____ often.", List.of("divide", "sing", "melt", "fly"), 0, "They do.",
                Type.FILL_BLANK);
        for (int seed = 0; seed < 20; seed++) {
            StudyMaterial shuffled = StudyParser.shuffled(new StudyMaterial("S.", List.of(tf, blank)), new Random(seed));
            assertEquals(tf, shuffled.questions().get(0));
            Question b = shuffled.questions().get(1);
            assertEquals(Type.FILL_BLANK, b.type());
            assertEquals("divide", b.options().get(b.answerIndex()));
        }
    }

    @Test
    void aTrueFalseStatementAndAMatchingAnswerAreTheSameFact() {
        Question tf = new Question("Mitochondria are the powerhouse of the cell.", StudyMaterial.TRUE_FALSE, 0, "Yes.",
                Type.TRUE_FALSE);
        Question choice = new Question("What are mitochondria?", List.of("The powerhouse of the cell", "b", "c", "d"), 0,
                "Yes.");
        Question other = new Question("Ribosomes build proteins.", StudyMaterial.TRUE_FALSE, 0, "Yes.", Type.TRUE_FALSE);
        assertTrue(StudyParser.sameFact(tf, choice));
        // two true/false questions both answered True aren't the same fact just for that
        assertFalse(StudyParser.sameFact(tf, other));
    }

    @Test
    void aMixedQuizKeepsEveryKind() {
        List<Question> questions = StudyParser.parse(reply(choice(1), choice(2), choice(3), TRUE_FALSE, FILL_BLANK),
                new Random(5)).orElseThrow().questions();
        assertEquals(List.of(Type.MULTIPLE_CHOICE, Type.MULTIPLE_CHOICE, Type.MULTIPLE_CHOICE, Type.TRUE_FALSE,
                Type.FILL_BLANK), questions.stream().map(Question::type).toList());
    }
}
