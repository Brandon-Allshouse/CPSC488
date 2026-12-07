package edu.cpsc488.brainfeed.quickcheck;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import edu.cpsc488.brainfeed.llm.UntrustedText;

import java.io.IOException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Checks the Quick check questions the LLM wrote before we save them (OWASP LLM05: model output is
 * untrusted input). The schema makes the shape likely, not certain, so every field is cleaned to
 * one line and length-checked, a field with a link, LaTeX or our own instructions in it is
 * refused, a question needs exactly 4 different options, and the answer (copied as text) has to
 * match one of them, so a saved question never has a wrong answer key that failed this check. A
 * reply with fewer than {@link #MIN_QUESTIONS} good questions is refused, so the writer asks once
 * more.
 *
 * <p>The rules are StudyParser's and FlashcardParser's, copied rather than shared because those
 * classes belong to their own prompts and change with them.
 */
final class QuickCheckParser {

    static final int MIN_QUESTIONS = 2;
    static final int MAX_QUESTIONS = 3;
    static final int OPTIONS = 4;
    // The same numbers as the video quiz and the CHECKs on the quick_checks table.
    static final int MAX_QUESTION = 300;
    static final int MAX_OPTION = 200;
    static final int MAX_EXPLANATION = 500;

    private static final ObjectMapper MAPPER = new ObjectMapper();
    // "A) ", "b. ", "3: " at the start of an option
    private static final Pattern OPTION_LABEL = Pattern.compile("^[A-Da-d1-4][).:]\\s+");
    // " A) Mutation B) Natural Selection ..." tacked onto the end of a question
    private static final Pattern LISTED_OPTIONS = Pattern.compile("\\s+[Aa1][).:]\\s.*[Bb2][).:]\\s.*$");
    // Only unmistakable addresses: a bare "evil.com" can't be told apart from "Node.js" or "e.g."
    private static final Pattern LINK = Pattern.compile("(?i)https?://|\\bwww\\.");
    // A backslash command, or $...$ holding a backslash, a brace or a control character. Checked
    // on the raw string, since JSON reads the "\f" of "\frac" as a form feed.
    private static final Pattern LATEX = Pattern.compile("\\\\[A-Za-z]{2,}|\\$[^$]*[\\\\{}\\p{Cc}][^$]*\\$");
    // "According to the article, ..." / "The text states that ..." at the start of an explanation
    private static final Pattern SOURCE_LEAD = Pattern.compile("(?i)^(?:(?:the|this) (?:article|text|source|"
            + "abstract|paper|page) (?:states|says|mentions|explains|notes|shows|describes|teaches) that"
            + "|according to (?:the|this) (?:article|text|source|abstract|paper|page)),?\\s+");
    // For comparing options: case, spacing, a trailing full stop and wrapping quotes don't make
    // two options different, or make an answer not match its option.
    private static final Pattern OPTION_TRIM = Pattern.compile("^[\"']+|[\"'.!?,;:]+$");

    /** One checked question. options has exactly {@link #OPTIONS} entries; answerIndex points into it. */
    record Question(String question, List<String> options, int answerIndex, String explanation) {
    }

    /** Static helpers only. */
    private QuickCheckParser() {
    }

    /**
     * The model's JSON as questions, bad ones dropped, at most {@link #MAX_QUESTIONS}. Empty if the
     * JSON is broken or fewer than {@link #MIN_QUESTIONS} questions survive.
     */
    static Optional<List<Question>> parse(String json) {
        JsonNode root;
        try {
            root = MAPPER.readTree(json == null ? "" : UntrustedText.stripThinking(json));
        } catch (IOException e) {
            return Optional.empty();
        }
        if (root == null || !root.isObject() || !root.path("questions").isArray()) {
            return Optional.empty();
        }
        List<Question> questions = new ArrayList<>();
        for (JsonNode item : root.path("questions")) {
            Optional<Question> question = question(item);
            // the same fact twice is one question's worth of practice
            if (question.isPresent() && questions.stream().noneMatch(q -> sameFact(q, question.get()))) {
                questions.add(question.get());
            }
            if (questions.size() == MAX_QUESTIONS) {
                break;
            }
        }
        return questions.size() < MIN_QUESTIONS ? Optional.empty() : Optional.of(List.copyOf(questions));
    }

    /** One question, or empty if any field is bad, two options match, or the answer isn't one of them. */
    static Optional<Question> question(JsonNode item) {
        if (item == null || !item.isObject()) {
            return Optional.empty();
        }
        String question = text(item.get("question"), MAX_QUESTION);
        String explanation = withoutSourceLead(text(item.get("explanation"), MAX_EXPLANATION));
        String answer = text(item.get("answer"), MAX_OPTION);
        JsonNode rawOptions = item.get("options");
        if (question == null || explanation == null || answer == null
                || echoesInstructions(question) || echoesInstructions(explanation)
                || rawOptions == null || !rawOptions.isArray() || rawOptions.size() != OPTIONS) {
            return Optional.empty();
        }
        List<String> cleaned = new ArrayList<>();
        for (JsonNode rawOption : rawOptions) {
            String option = text(rawOption, MAX_OPTION);
            if (option == null) {
                return Optional.empty();
            }
            cleaned.add(option);
        }
        // Labels like "A) Mutation" only get in the way of the page's own buttons. Only stripped
        // when every option has one, so an option that really starts with "A. " is left alone.
        if (cleaned.stream().allMatch(option -> OPTION_LABEL.matcher(option).find())) {
            cleaned.replaceAll(option -> OPTION_LABEL.matcher(option).replaceFirst(""));
            answer = OPTION_LABEL.matcher(answer).replaceFirst("");
            question = LISTED_OPTIONS.matcher(question).replaceFirst("");
        }
        List<String> options = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        int answerIndex = -1;
        for (String option : cleaned) {
            // two options that read the same would make the question unanswerable
            if (option.isEmpty() || !seen.add(optionKey(option))) {
                return Optional.empty();
            }
            if (optionKey(option).equals(optionKey(answer))) {
                answerIndex = options.size();
            }
            options.add(option);
        }
        if (answerIndex < 0 || question.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new Question(question, List.copyOf(options), answerIndex, explanation));
    }

    /**
     * True if two questions ask about the same fact: the same question, or right answers where one
     * is the other or has it inside as whole words. The same rule as StudyParser.sameFact.
     */
    static boolean sameFact(Question a, Question b) {
        if (optionKey(a.question()).equals(optionKey(b.question()))) {
            return true;
        }
        List<String> first = List.of(optionKey(a.options().get(a.answerIndex())).split("\\s+"));
        List<String> second = List.of(optionKey(b.options().get(b.answerIndex())).split("\\s+"));
        List<String> shorter = first.size() <= second.size() ? first : second;
        List<String> longer = shorter == first ? second : first;
        return shorter.equals(longer) || (shorter.size() >= 2 && Collections.indexOfSubList(longer, shorter) >= 0);
    }

    /**
     * The same questions with each one's options in a random order and the answer index moved with
     * them. Gemma puts the right answer third most of the time (StudyParser.shuffled), and the
     * model can't really pick at random, so it's done here.
     */
    static List<Question> shuffled(List<Question> questions, Random random) {
        List<Question> out = new ArrayList<>();
        for (Question question : questions) {
            List<String> options = new ArrayList<>(question.options());
            String answer = options.get(question.answerIndex());
            Collections.shuffle(options, random);
            // options are all different (checked in question()), so indexOf finds the right one
            out.add(new Question(question.question(), List.copyOf(options), options.indexOf(answer),
                    question.explanation()));
        }
        return List.copyOf(out);
    }

    /**
     * A cleaned, non-blank string of at most maxLength characters, or null if it isn't one or has
     * a link or LaTeX in it. Links never reach the model (UntrustedText removes them), so one in a
     * reply was made up or spelled out by an injection.
     */
    static String text(JsonNode node, int maxLength) {
        String cleaned = UntrustedText.field(node, maxLength);
        // after the length check, so the patterns only ever run on short text
        if (cleaned == null || LATEX.matcher(node.textValue()).find() || hasLink(cleaned)) {
            return null;
        }
        return cleaned;
    }

    /** True if the text has a web address. NFKC first, so full-width "ｗｗｗ." counts too. */
    static boolean hasLink(String text) {
        return LINK.matcher(Normalizer.normalize(text, Normalizer.Form.NFKC)).find();
    }

    /** The text without a leading "According to the article,", starting with a capital. */
    static String withoutSourceLead(String text) {
        if (text == null) {
            return null;
        }
        String rest = SOURCE_LEAD.matcher(text).replaceFirst("");
        if (rest.equals(text) || rest.isEmpty()) {
            return text;
        }
        return rest.substring(0, 1).toUpperCase(Locale.ROOT) + rest.substring(1);
    }

    /** The form options are compared in: lower case, without wrapping quotes or a trailing mark. */
    static String optionKey(String option) {
        return OPTION_TRIM.matcher(option.toLowerCase(Locale.ROOT)).replaceAll("").strip();
    }

    // Long enough that normal sentences about a topic don't match by chance.
    static final int ECHO_WORDS = 6;
    private static final Set<String> INSTRUCTION_RUNS = runs(QuickCheckPrompt.SYSTEM);

    /**
     * True if the text repeats a run of {@link #ECHO_WORDS} words from our instructions: the model
     * reciting its prompt instead of writing a question, or a source that talked it into doing so.
     */
    static boolean echoesInstructions(String text) {
        String[] words = words(text);
        for (int i = 0; i + ECHO_WORDS <= words.length; i++) {
            if (INSTRUCTION_RUNS.contains(String.join(" ", Arrays.copyOfRange(words, i, i + ECHO_WORDS)))) {
                return true;
            }
        }
        return false;
    }

    /** Every run of ECHO_WORDS words in the text. */
    private static Set<String> runs(String text) {
        String[] words = words(text);
        Set<String> runs = new HashSet<>();
        for (int i = 0; i + ECHO_WORDS <= words.length; i++) {
            runs.add(String.join(" ", Arrays.copyOfRange(words, i, i + ECHO_WORDS)));
        }
        return runs;
    }

    /** Lower-case ASCII words; anything else splits them. */
    private static String[] words(String text) {
        String letters = text.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", " ").strip();
        return letters.isEmpty() ? new String[0] : letters.split(" ");
    }
}
