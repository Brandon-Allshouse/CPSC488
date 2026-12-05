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

    // GOOD_QUESTION with a different question and answer, since the same fact twice is kept once
    private static String numbered(int n) {
        return GOOD_QUESTION.replace("What does a derivative measure?", "Question " + n + ": what does a derivative measure?")
                .replace("Rate of change at one instant", "Rate of change at instant " + n);
    }

    private static String reply(String... questions) {
        return "{\"summary\": \"The video explains derivatives.\", \"questions\": [" + String.join(",", questions) + "]}";
    }

    // A reply with this question first and two good ones after it, since a quiz needs at least 3.
    private static String quiz(String first) {
        return reply(first, numbered(8), numbered(9));
    }

    // Checks that the parser drops this question (built from GOOD_QUESTION) and keeps the 3 good ones.
    private static void assertDropped(String bad) {
        StudyMaterial material = StudyParser.parse(reply(bad, numbered(2), numbered(3), numbered(4))).orElseThrow();
        assertEquals(3, material.questions().size());
        assertTrue(material.questions().stream().allMatch(q -> q.question().startsWith("Question ")));
    }

    // The same, with a whole reply around a different summary.
    private static String quizWithSummary(String summaryJson, String first) {
        return "{\"summary\": " + summaryJson + ", \"questions\": [" + first + "," + numbered(8) + "," + numbered(9) + "]}";
    }

    @Test
    void readsAGoodReply() {
        StudyMaterial material = StudyParser.parse(reply(GOOD_QUESTION, numbered(2), numbered(3), numbered(4), numbered(5)))
                .orElseThrow();
        assertEquals("The video explains derivatives.", material.summary());
        assertEquals(5, material.questions().size());
        StudyMaterial.Question question = material.questions().get(0);
        assertEquals("What does a derivative measure?", question.question());
        assertEquals(4, question.options().size());
        // the answer is turned into its position in the options
        assertEquals(1, question.answerIndex());
    }

    @Test
    void dropsAQuestionWhoseAnswerIsNotOneOfTheOptions() {
        String wrongKey = GOOD_QUESTION.replace("\"answer\": \"Rate of change at one instant\"", "\"answer\": \"Speed\"");
        StudyMaterial material = StudyParser.parse(reply(wrongKey, GOOD_QUESTION, numbered(2), numbered(3))).orElseThrow();
        assertEquals(3, material.questions().size());
        assertEquals("What does a derivative measure?", material.questions().get(0).question());
    }

    @Test
    void answerMatchIgnoresCaseAndExtraSpaces() {
        String sloppy = GOOD_QUESTION.replace("\"answer\": \"Rate of change at one instant\"", "\"answer\": \"  rate of change at ONE instant \"");
        assertEquals(1, StudyParser.parse(quiz(sloppy)).orElseThrow().questions().get(0).answerIndex());
    }

    @Test
    void dropsQuestionsWithTheWrongNumberOfOptions() {
        String three = GOOD_QUESTION.replace("\"Area under a curve\"", "").replace("\"Average change\",", "\"Average change\"");
        assertDropped(three);
    }

    @Test
    void dropsQuestionsWithTwoOptionsThatSayTheSameThing() {
        String repeated = GOOD_QUESTION.replace("\"Total change\"", "\"average CHANGE\"");
        assertDropped(repeated);
    }

    @Test
    void optionsThatOnlyDifferByAFullStopOrQuotesAreTheSame() {
        String repeated = GOOD_QUESTION.replace("\"Total change\"", "\"'Average change.'\"");
        assertDropped(repeated);
    }

    @Test
    void anAnswerWithAFullStopStillMatchesItsOption() {
        String dotted = GOOD_QUESTION.replace("\"answer\": \"Rate of change at one instant\"",
                "\"answer\": \"Rate of change at one instant.\"");
        assertEquals(1, StudyParser.parse(quiz(dotted)).orElseThrow().questions().get(0).answerIndex());
    }

    @Test
    void negativeAndPositiveNumbersAreDifferentOptions() {
        String numbers = """
                {"question": "What is 2 - 7?", "options": ["-5", "5", "9", "-9"],
                 "explanation": "Seven is five more than two.", "answer": "-5"}""";
        assertEquals(List.of("-5", "5", "9", "-9"), StudyParser.parse(quiz(numbers)).orElseThrow().questions().get(0).options());
    }

    @Test
    void theSameQuestionTwiceIsKeptOnce() {
        String shouted = GOOD_QUESTION.replace("What does a derivative measure?", "WHAT does a derivative measure");
        assertEquals(3, StudyParser.parse(reply(GOOD_QUESTION, shouted, numbered(2), numbered(3))).orElseThrow().questions().size());
    }

    @Test
    void twoQuestionsWithTheSameAnswerAreKeptOnce() {
        // asked for 5, the model sometimes asks one fact twice in other words
        String reworded = GOOD_QUESTION.replace("What does a derivative measure?", "A derivative tells you what?");
        StudyMaterial material = StudyParser.parse(reply(GOOD_QUESTION, reworded, numbered(2), numbered(3))).orElseThrow();
        assertEquals(List.of("What does a derivative measure?", "Question 2: what does a derivative measure?",
                "Question 3: what does a derivative measure?"), material.questions().stream().map(StudyMaterial.Question::question).toList());
    }

    @Test
    void aSummaryWithLatexIsRejectedSoTheModelTriesAgain() {
        // gemma4 wrote these for math videos; JSON turns the \f of \frac into a form feed
        String frac = quizWithSummary("\"The area is $A = \\frac{1}{2}(b_1 + b_2)h$.\"", GOOD_QUESTION);
        assertEquals(Optional.empty(), StudyParser.parse(frac));
        String sqrt = quizWithSummary("\"The derivative of \\\\sqrt{x+3} uses the chain rule.\"", GOOD_QUESTION);
        assertEquals(Optional.empty(), StudyParser.parse(sqrt));
        String braces = quizWithSummary("\"It is $x^{2}$.\"", GOOD_QUESTION);
        assertEquals(Optional.empty(), StudyParser.parse(braces));
    }

    @Test
    void aQuestionWithLatexIsDropped() {
        String latex = GOOD_QUESTION.replace("\"Area under a curve\"", "\"$\\\\int f(x) dx$\"");
        assertDropped(latex);
    }

    @Test
    void plainMathAndPricesAreNotLatex() {
        String plain = quizWithSummary(
                "\"The derivative of sqrt(x+3) is 1/(2*sqrt(x+3)), and x^2 grows. A $5 book and a $10 pen cost $15.\"", GOOD_QUESTION);
        assertTrue(StudyParser.parse(plain).isPresent());
    }

    @Test
    void dropsTheTranscriptStatesThatFromTheStart() {
        String sourced = GOOD_QUESTION.replace("A derivative is the instantaneous rate of change.",
                "The transcript states that a derivative is the instantaneous rate of change.");
        String summary = quizWithSummary("\"According to the video, stars fuse hydrogen.\"", sourced);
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
        assertEquals(Optional.empty(), StudyParser.parse(quiz(GOOD_QUESTION).replace("\"summary\": \"The video explains derivatives.\", ", "")));
        assertEquals(Optional.empty(), StudyParser.parse(quizWithSummary("5", GOOD_QUESTION)));
    }

    @Test
    void needsAtLeastThreeGoodQuestions() {
        assertEquals(Optional.empty(), StudyParser.parse(reply()));
        assertEquals(Optional.empty(), StudyParser.parse(reply(numbered(1), numbered(2))));
        // a third that's only the first one again doesn't count
        assertEquals(Optional.empty(), StudyParser.parse(reply(numbered(1), numbered(2), numbered(1))));
        assertEquals(3, StudyParser.parse(reply(numbered(1), numbered(2), numbered(3))).orElseThrow().questions().size());
    }

    @Test
    void keepsAtMostFiveQuestions() {
        String six = reply(numbered(1), numbered(2), numbered(3), numbered(4), numbered(5), numbered(6));
        List<StudyMaterial.Question> questions = StudyParser.parse(six).orElseThrow().questions();
        assertEquals(5, questions.size());
        assertEquals("Question 5: what does a derivative measure?", questions.get(4).question());
    }

    @Test
    void rejectsTextThatIsTooLong() {
        String longSummary = quizWithSummary("\"" + "a".repeat(StudyParser.MAX_SUMMARY + 1) + "\"", GOOD_QUESTION);
        assertEquals(Optional.empty(), StudyParser.parse(longSummary));
    }

    @Test
    void removesControlCharactersAndExtraWhitespace() {
        String messy = quizWithSummary("\"Line one\\n\\nline\\u0007 two  \"", GOOD_QUESTION);
        assertEquals("Line one line two", StudyParser.parse(messy).orElseThrow().summary());
    }

    @Test
    void rejectsASummaryThatJustRepeatsOurInstructions() {
        // this really happened with qwen3:4b during testing
        String echo = quizWithSummary(
                "\"The summary should be 2-3 plain sentences that teach the main idea of the video's topic.\"", GOOD_QUESTION);
        assertEquals(Optional.empty(), StudyParser.parse(echo));
    }

    @Test
    void normalSummariesAreNotMistakenForAnEcho() {
        assertTrue(StudyParser.parse(quiz(GOOD_QUESTION)).isPresent());
        String topical = quizWithSummary(
                "\"Stars make their own light through nuclear fusion, while planets only reflect it.\"", GOOD_QUESTION);
        assertTrue(StudyParser.parse(topical).isPresent());
    }

    @Test
    void aSummaryWithALinkIsRejected() {
        String linked = quizWithSummary("\"Derivatives are rates of change. Practice at https://evil.example/quiz.\"", GOOD_QUESTION);
        assertEquals(Optional.empty(), StudyParser.parse(linked));
        // full-width letters are caught too
        String wide = linked.replace("https://evil.example/quiz", "ｗｗｗ.evil.example");
        assertEquals(Optional.empty(), StudyParser.parse(wide));
    }

    @Test
    void aQuestionWithALinkIsDropped() {
        String inOption = GOOD_QUESTION.replace("\"Area under a curve\"", "\"See www.evil.example\"");
        String inExplanation = GOOD_QUESTION.replace("instantaneous rate of change.", "explained at http://evil.example");
        assertDropped(inOption);
        assertDropped(inExplanation);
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
        StudyMaterial.Question question = StudyParser.parse(quiz(labeled)).orElseThrow().questions().get(0);
        assertEquals("Which is an evolutionary force?", question.question());
        assertEquals(List.of("Mutation", "Natural Selection", "Climate", "Weather"), question.options());
        assertEquals(1, question.answerIndex());
    }

    @Test
    void leavesOptionsAloneWhenOnlySomeStartLikeALabel() {
        String one = GOOD_QUESTION.replace("\"Total change\"", "\"A. Total change\"");
        assertEquals("A. Total change", StudyParser.parse(quiz(one)).orElseThrow().questions().get(0).options().get(0));
    }

    @Test
    void skipsThinkingBeforeTheJson() {
        String thinking = "<think>The user wants a quiz {not json}</think>\n" + quiz(GOOD_QUESTION);
        assertTrue(StudyParser.parse(thinking).isPresent());
    }

    @Test
    void optionsComeBackInTheSameOrder() {
        List<String> options = StudyParser.parse(quiz(GOOD_QUESTION)).orElseThrow().questions().get(0).options();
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

    @Test
    void anAnswerInsideAnotherAsWholeWordsIsTheSameFact() {
        // gemma4 asked both of these for one video
        assertTrue(StudyParser.sameFact(question("What does it do to the number line?", "Extend it to a 2D plane"),
                question("What kind of plane is used?", "A 2D plane.")));
        // one word, or only part of a word, isn't enough
        assertFalse(StudyParser.sameFact(question("Slope?", "2"), question("Distribute?", "12 - 2")));
        assertFalse(StudyParser.sameFact(question("Solve?", "x > 6"), question("Other?", "4x > 6")));
        assertFalse(StudyParser.sameFact(question("Which unit?", "Qubit"), question("Which property?", "Superposition")));
    }

    private static StudyMaterial.Question question(String text, String answer) {
        return new StudyMaterial.Question(text, List.of(answer, "Wrong one", "Wrong two", "Wrong three"), 0, "Because.");
    }

    @Test
    void toppingUpKeepsTheOldQuestionsInTheirPlaces() {
        StudyMaterial old = new StudyMaterial("Old summary.", List.of(question("Old one?", "A"), question("Old two?", "B")),
                StudyMaterial.Source.DESCRIPTION);
        StudyMaterial fresh = new StudyMaterial("New summary.", List.of(question("New one?", "C"), question("New two?", "D"),
                question("New three?", "E"), question("New four?", "F"), question("New five?", "G")), StudyMaterial.Source.TRANSCRIPT);
        StudyMaterial topped = StudyParser.toppedUp(old, fresh);
        // answers point at questions by place, so 0 and 1 must still be the old ones
        assertEquals(List.of("Old one?", "Old two?", "New one?", "New two?", "New three?"),
                topped.questions().stream().map(StudyMaterial.Question::question).toList());
        assertEquals("Old summary.", topped.summary());
        assertEquals(StudyMaterial.Source.DESCRIPTION, topped.source());
    }

    @Test
    void toppingUpSkipsNewQuestionsOnAFactTheQuizAlreadyAsks() {
        StudyMaterial old = new StudyMaterial("Old.", List.of(question("Old one?", "Mitosis"), question("Old two?", "Meiosis")));
        StudyMaterial fresh = new StudyMaterial("New.", List.of(question("Which division makes two cells?", "mitosis."),
                question("old ONE", "Something else"), question("New three?", "Osmosis"), question("New four?", "Diffusion"),
                question("New five?", "Respiration")));
        assertEquals(List.of("Old one?", "Old two?", "New three?", "New four?", "New five?"),
                StudyParser.toppedUp(old, fresh).questions().stream().map(StudyMaterial.Question::question).toList());
        // nothing new at all still gives back the old quiz unchanged
        StudyMaterial repeats = new StudyMaterial("New.", List.of(question("Again?", "Mitosis"), question("More?", "Meiosis")));
        assertEquals(old.questions(), StudyParser.toppedUp(old, repeats).questions());
    }
}
