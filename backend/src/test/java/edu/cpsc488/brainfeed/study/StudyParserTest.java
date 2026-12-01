package edu.cpsc488.brainfeed.study;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

// The model's output is untrusted, so these check that only clean, answerable questions get through.
class StudyParserTest {

    private static final String GOOD_QUESTION = """
            {"question": "What does a derivative measure?",
             "options": ["Total change", "Rate of change at one instant", "Average change", "Area under a curve"],
             "explanation": "A derivative is the instantaneous rate of change.",
             "answer": "Rate of change at one instant"}""";

    // GOOD_QUESTION with a different question text, since the same question twice is kept once
    private static String numbered(int n) {
        return GOOD_QUESTION.replace("What does a derivative measure?", "Question " + n + ": what does a derivative measure?");
    }

    private static String reply(String... questions) {
        return "{\"summary\": \"The video explains derivatives.\", \"questions\": [" + String.join(",", questions) + "]}";
    }

    @Test
    void readsAGoodReply() {
        StudyMaterial material = StudyParser.parse(reply(GOOD_QUESTION, numbered(2))).orElseThrow();
        assertEquals("The video explains derivatives.", material.summary());
        assertEquals(2, material.questions().size());
        StudyMaterial.Question question = material.questions().get(0);
        assertEquals("What does a derivative measure?", question.question());
        assertEquals(4, question.options().size());
        // the answer is turned into its position in the options
        assertEquals(1, question.answerIndex());
    }

    @Test
    void dropsAQuestionWhoseAnswerIsNotOneOfTheOptions() {
        String wrongKey = GOOD_QUESTION.replace("\"answer\": \"Rate of change at one instant\"", "\"answer\": \"Speed\"");
        StudyMaterial material = StudyParser.parse(reply(wrongKey, GOOD_QUESTION)).orElseThrow();
        assertEquals(1, material.questions().size());
    }

    @Test
    void answerMatchIgnoresCaseAndExtraSpaces() {
        String sloppy = GOOD_QUESTION.replace("\"answer\": \"Rate of change at one instant\"", "\"answer\": \"  rate of change at ONE instant \"");
        assertEquals(1, StudyParser.parse(reply(sloppy)).orElseThrow().questions().get(0).answerIndex());
    }

    @Test
    void dropsQuestionsWithTheWrongNumberOfOptions() {
        String three = GOOD_QUESTION.replace("\"Area under a curve\"", "").replace("\"Average change\",", "\"Average change\"");
        assertEquals(Optional.empty(), StudyParser.parse(reply(three)));
    }

    @Test
    void dropsQuestionsWithTwoOptionsThatSayTheSameThing() {
        String repeated = GOOD_QUESTION.replace("\"Total change\"", "\"average CHANGE\"");
        assertEquals(Optional.empty(), StudyParser.parse(reply(repeated)));
    }

    @Test
    void optionsThatOnlyDifferByAFullStopOrQuotesAreTheSame() {
        String repeated = GOOD_QUESTION.replace("\"Total change\"", "\"'Average change.'\"");
        assertEquals(Optional.empty(), StudyParser.parse(reply(repeated)));
    }

    @Test
    void anAnswerWithAFullStopStillMatchesItsOption() {
        String dotted = GOOD_QUESTION.replace("\"answer\": \"Rate of change at one instant\"",
                "\"answer\": \"Rate of change at one instant.\"");
        assertEquals(1, StudyParser.parse(reply(dotted)).orElseThrow().questions().get(0).answerIndex());
    }

    @Test
    void negativeAndPositiveNumbersAreDifferentOptions() {
        String numbers = """
                {"question": "What is 2 - 7?", "options": ["-5", "5", "9", "-9"],
                 "explanation": "Seven is five more than two.", "answer": "-5"}""";
        assertEquals(List.of("-5", "5", "9", "-9"), StudyParser.parse(reply(numbers)).orElseThrow().questions().get(0).options());
    }

    @Test
    void theSameQuestionTwiceIsKeptOnce() {
        String shouted = GOOD_QUESTION.replace("What does a derivative measure?", "WHAT does a derivative measure");
        assertEquals(1, StudyParser.parse(reply(GOOD_QUESTION, shouted)).orElseThrow().questions().size());
    }

    @Test
    void aSummaryWithLatexIsRejectedSoTheModelTriesAgain() {
        // gemma4 wrote these for math videos; JSON turns the \f of \frac into a form feed
        String frac = "{\"summary\": \"The area is $A = \\frac{1}{2}(b_1 + b_2)h$.\", \"questions\": [" + GOOD_QUESTION + "]}";
        assertEquals(Optional.empty(), StudyParser.parse(frac));
        String sqrt = "{\"summary\": \"The derivative of \\\\sqrt{x+3} uses the chain rule.\", \"questions\": [" + GOOD_QUESTION + "]}";
        assertEquals(Optional.empty(), StudyParser.parse(sqrt));
        String braces = "{\"summary\": \"It is $x^{2}$.\", \"questions\": [" + GOOD_QUESTION + "]}";
        assertEquals(Optional.empty(), StudyParser.parse(braces));
    }

    @Test
    void aQuestionWithLatexIsDropped() {
        String latex = GOOD_QUESTION.replace("\"Area under a curve\"", "\"$\\\\int f(x) dx$\"");
        StudyMaterial material = StudyParser.parse(reply(latex, GOOD_QUESTION)).orElseThrow();
        assertEquals(1, material.questions().size());
    }

    @Test
    void plainMathAndPricesAreNotLatex() {
        String plain = "{\"summary\": \"The derivative of sqrt(x+3) is 1/(2*sqrt(x+3)), and x^2 grows. A $5 book and a $10 pen cost $15.\", "
                + "\"questions\": [" + GOOD_QUESTION + "]}";
        assertTrue(StudyParser.parse(plain).isPresent());
    }

    @Test
    void dropsTheTranscriptStatesThatFromTheStart() {
        String sourced = GOOD_QUESTION.replace("A derivative is the instantaneous rate of change.",
                "The transcript states that a derivative is the instantaneous rate of change.");
        String summary = "{\"summary\": \"According to the video, stars fuse hydrogen.\", \"questions\": [" + sourced + "]}";
        StudyMaterial material = StudyParser.parse(summary).orElseThrow();
        assertEquals("Stars fuse hydrogen.", material.summary());
        assertEquals("A derivative is the instantaneous rate of change.", material.questions().get(0).explanation());
        assertEquals("Ctrl T makes a table.", StudyParser.withoutSourceLead("The video's description clearly says that Ctrl T makes a table."));
        // only when a whole sentence follows: "The video explains derivatives." has nothing to stand on its own
        assertEquals("The video explains derivatives.", StudyParser.withoutSourceLead("The video explains derivatives."));
    }

    @Test
    void rejectsBrokenJsonAndMissingSummary() {
        assertEquals(Optional.empty(), StudyParser.parse("not json"));
        assertEquals(Optional.empty(), StudyParser.parse(""));
        assertEquals(Optional.empty(), StudyParser.parse(null));
        assertEquals(Optional.empty(), StudyParser.parse("[]"));
        assertEquals(Optional.empty(), StudyParser.parse("{\"questions\": [" + GOOD_QUESTION + "]}"));
        assertEquals(Optional.empty(), StudyParser.parse("{\"summary\": 5, \"questions\": [" + GOOD_QUESTION + "]}"));
    }

    @Test
    void needsAtLeastOneGoodQuestion() {
        assertEquals(Optional.empty(), StudyParser.parse(reply()));
    }

    @Test
    void keepsAtMostThreeQuestions() {
        String four = reply(numbered(1), numbered(2), numbered(3), numbered(4));
        assertEquals(3, StudyParser.parse(four).orElseThrow().questions().size());
    }

    @Test
    void rejectsTextThatIsTooLong() {
        String longSummary = "{\"summary\": \"" + "a".repeat(StudyParser.MAX_SUMMARY + 1) + "\", \"questions\": [" + GOOD_QUESTION + "]}";
        assertEquals(Optional.empty(), StudyParser.parse(longSummary));
    }

    @Test
    void removesControlCharactersAndExtraWhitespace() {
        String messy = "{\"summary\": \"Line one\\n\\nline\\u0007 two  \", \"questions\": [" + GOOD_QUESTION + "]}";
        assertEquals("Line one line two", StudyParser.parse(messy).orElseThrow().summary());
    }

    @Test
    void rejectsASummaryThatJustRepeatsOurInstructions() {
        // this really happened with qwen3:4b during testing
        String echo = "{\"summary\": \"The summary should be 2-3 plain sentences that teach the main idea of the video's topic.\", "
                + "\"questions\": [" + GOOD_QUESTION + "]}";
        assertEquals(Optional.empty(), StudyParser.parse(echo));
    }

    @Test
    void normalSummariesAreNotMistakenForAnEcho() {
        assertTrue(StudyParser.parse(reply(GOOD_QUESTION)).isPresent());
        String topical = "{\"summary\": \"Stars make their own light through nuclear fusion, while planets only reflect it.\", "
                + "\"questions\": [" + GOOD_QUESTION + "]}";
        assertTrue(StudyParser.parse(topical).isPresent());
    }

    @Test
    void aSummaryWithALinkIsRejected() {
        String linked = "{\"summary\": \"Derivatives are rates of change. Practice at https://evil.example/quiz.\", "
                + "\"questions\": [" + GOOD_QUESTION + "]}";
        assertEquals(Optional.empty(), StudyParser.parse(linked));
        // full-width letters are caught too
        String wide = linked.replace("https://evil.example/quiz", "ｗｗｗ.evil.example");
        assertEquals(Optional.empty(), StudyParser.parse(wide));
    }

    @Test
    void aQuestionWithALinkIsDropped() {
        String inOption = GOOD_QUESTION.replace("\"Area under a curve\"", "\"See www.evil.example\"");
        String inExplanation = GOOD_QUESTION.replace("instantaneous rate of change.", "explained at http://evil.example");
        StudyMaterial material = StudyParser.parse(reply(inOption, inExplanation, GOOD_QUESTION)).orElseThrow();
        assertEquals(1, material.questions().size());
    }

    @Test
    void dotsInNormalTextAreNotLinks() {
        assertFalse(StudyParser.hasLink("Node.js runs JavaScript, e.g. on a server."));
        assertTrue(StudyParser.hasLink("Go to WWW.example.org"));
    }

    @Test
    void stripsLetterLabelsFromOptionsAndTheQuestion() {
        // gemma4:e4b wrote it like this during testing
        String labeled = """
                {"question": "Which is an evolutionary force? A) Mutation B) Natural Selection C) Climate D) Weather",
                 "options": ["A) Mutation", "B) Natural Selection", "C) Climate", "D) Weather"],
                 "explanation": "Natural selection is one.", "answer": "B) Natural Selection"}""";
        StudyMaterial.Question question = StudyParser.parse(reply(labeled)).orElseThrow().questions().get(0);
        assertEquals("Which is an evolutionary force?", question.question());
        assertEquals(List.of("Mutation", "Natural Selection", "Climate", "Weather"), question.options());
        assertEquals(1, question.answerIndex());
    }

    @Test
    void leavesOptionsAloneWhenOnlySomeStartLikeALabel() {
        String one = GOOD_QUESTION.replace("\"Total change\"", "\"A. Total change\"");
        assertEquals("A. Total change", StudyParser.parse(reply(one)).orElseThrow().questions().get(0).options().get(0));
    }

    @Test
    void skipsThinkingBeforeTheJson() {
        String thinking = "<think>The user wants a quiz {not json}</think>\n" + reply(GOOD_QUESTION);
        assertTrue(StudyParser.parse(thinking).isPresent());
    }

    @Test
    void optionsComeBackInTheSameOrder() {
        List<String> options = StudyParser.parse(reply(GOOD_QUESTION)).orElseThrow().questions().get(0).options();
        assertEquals(List.of("Total change", "Rate of change at one instant", "Average change", "Area under a curve"), options);
    }

    @Test
    void shufflingMovesTheAnswerKeyWithItsOption() {
        StudyMaterial.Question question = new StudyMaterial.Question("Where is the Krebs cycle?",
                List.of("Cytoplasm", "Nucleus", "Mitochondrial matrix", "Ribosome"), 2, "It's in the matrix.");
        StudyMaterial material = new StudyMaterial("The Krebs cycle makes NADH.", List.of(question));
        for (int seed = 0; seed < 50; seed++) {
            StudyMaterial.Question mixed = StudyParser.shuffled(material, new Random(seed)).questions().get(0);
            assertEquals("Mitochondrial matrix", mixed.options().get(mixed.answerIndex()));
            assertEquals(Set.copyOf(question.options()), Set.copyOf(mixed.options()));
            assertEquals(question.question(), mixed.question());
            assertEquals(question.explanation(), mixed.explanation());
        }
    }

    @Test
    void shufflingSpreadsTheAnswerOverAllFourSpots() {
        // the model put the answer third almost every time; after shuffling every spot gets used
        StudyMaterial.Question question = new StudyMaterial.Question("Q?", List.of("a", "b", "c", "d"), 2, "Because.");
        StudyMaterial material = new StudyMaterial("Summary.", List.of(question));
        int[] spots = new int[4];
        Random random = new Random(488);
        for (int i = 0; i < 400; i++) {
            spots[StudyParser.shuffled(material, random).questions().get(0).answerIndex()]++;
        }
        for (int count : spots) {
            assertTrue(count > 60, "each spot should get roughly 100 of 400, got " + java.util.Arrays.toString(spots));
        }
    }
}
