package edu.cpsc488.brainfeed.study;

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
 * Checks what the LLM wrote before we save it. The schema in {@link StudyPrompt} makes the shape
 * likely but not guaranteed, and small models still slip up, so we treat the output like any
 * other untrusted input: every field is cleaned and length-checked, and a question is only kept if
 * its answer matches one of its options exactly. A quiz with a wrong answer key is worse than none.
 */
final class StudyParser {

    static final int MAX_SUMMARY = 1000;
    static final int MAX_QUESTION = 300;
    static final int MAX_OPTION = 200;
    static final int MAX_EXPLANATION = 500;
    static final int OPTIONS = StudyMaterial.OPTIONS;
    static final int MAX_QUESTIONS = StudyMaterial.MAX_QUESTIONS;
    static final int MIN_QUESTIONS = StudyMaterial.MIN_QUESTIONS;

    private static final ObjectMapper MAPPER = new ObjectMapper();
    // "A) ", "b. ", "3: " at the start of an option
    private static final Pattern OPTION_LABEL = Pattern.compile("^[A-Da-d1-4][).:]\\s+");
    // " A) Mutation B) Natural Selection ..." tacked onto the end of a question
    private static final Pattern LISTED_OPTIONS = Pattern.compile("\\s+[Aa1][).:]\\s.*[Bb2][).:]\\s.*$");
    // Only unmistakable addresses: a bare "evil.com" can't be told apart from "Node.js" or "e.g."
    private static final Pattern LINK = Pattern.compile("(?i)https?://|\\bwww\\.");
    // LaTeX ("$\frac{1}{2}$") is unreadable as plain text. Checked on the raw string, since JSON
    // reads the "\f" of "\frac" as a form feed, which the cleanup would then hide: a backslash
    // command, or $...$ holding a backslash, a brace or a control character. "$5 and $10" is fine.
    private static final Pattern LATEX = Pattern.compile("\\\\[A-Za-z]{2,}|\\$[^$]*[\\\\{}\\p{Cc}][^$]*\\$");
    // "The transcript states that Ctrl T makes a table." gemma4 opens some explanations like this
    // even when asked not to; what follows "that" is a whole sentence on its own.
    private static final Pattern SOURCE_LEAD = Pattern.compile("(?i)^(?:(?:the|this) (?:video|transcript|description|"
            + "speaker|lesson)(?:'s (?:title|description|transcript))?(?: \\w+ly)? (?:states|says|mentions|explains|"
            + "notes|shows|confirms|indicates|specifies|teaches|describes|demonstrates) that|according to (?:the|this) "
            + "(?:video|transcript|description|speaker|lesson)),?\\s+");
    // For comparing options: case, spacing, a trailing full stop and wrapping quotes don't make
    // two options different, or make an answer not match its option.
    private static final Pattern OPTION_TRIM = Pattern.compile("^[\"']+|[\"'.!?,;:]+$");

    /** Static helpers only. */
    private StudyParser() {
    }

    /**
     * Turns the model's JSON into study material. Bad questions are dropped, and so is a question
     * on the same fact as an earlier one ({@link #sameFact}). Returns empty when the JSON is broken,
     * the summary is missing, or fewer than {@link #MIN_QUESTIONS} questions survived, so the
     * generator asks again.
     */
    static Optional<StudyMaterial> parse(String json) {
        JsonNode root;
        try {
            root = MAPPER.readTree(json == null ? "" : stripThinking(json));
        } catch (IOException e) {
            return Optional.empty();
        }
        if (root == null || !root.isObject()) {
            return Optional.empty();
        }
        String summary = withoutSourceLead(text(root.get("summary"), MAX_SUMMARY));
        if (summary == null || echoesInstructions(summary) || hasLink(summary)) {
            return Optional.empty();
        }
        List<StudyMaterial.Question> questions = new ArrayList<>();
        for (JsonNode item : root.path("questions")) {
            Optional<StudyMaterial.Question> question = question(item);
            // the same fact twice would score twice for one thing learned
            if (question.isPresent() && questions.stream().noneMatch(q -> sameFact(q, question.get()))) {
                questions.add(question.get());
            }
            if (questions.size() == MAX_QUESTIONS) {
                break;
            }
        }
        return questions.size() < MIN_QUESTIONS
                ? Optional.empty()
                : Optional.of(new StudyMaterial(summary, List.copyOf(questions)));
    }

    /**
     * True if two questions ask about the same fact: the same question, or right answers where one
     * is the other or has it inside as whole words ("A 2D plane" and "Extend it to a 2D plane").
     * Asked for 5, gemma4 sometimes asks one thing twice in other words (1 of 6 videos in our
     * check), and the answers give it away. A one-word answer only counts when it's the same, so
     * "2" doesn't match "2x" or "12 - 2".
     */
    static boolean sameFact(StudyMaterial.Question a, StudyMaterial.Question b) {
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
     * An older, shorter quiz with new questions added after its own, up to {@link #MAX_QUESTIONS}.
     * The saved questions keep their places, because quiz_attempts and missed_question_clears point
     * at a question by its place in the list: answers already given still mean the same question.
     * New questions on a fact the quiz already asks about are skipped. The summary and source stay.
     */
    static StudyMaterial toppedUp(StudyMaterial saved, StudyMaterial fresh) {
        List<StudyMaterial.Question> questions = new ArrayList<>(saved.questions());
        for (StudyMaterial.Question question : fresh.questions()) {
            if (questions.size() >= MAX_QUESTIONS) {
                break;
            }
            if (questions.stream().noneMatch(q -> sameFact(q, question))) {
                questions.add(question);
            }
        }
        return new StudyMaterial(saved.summary(), List.copyOf(questions), saved.source());
    }

    /** One question, or empty if any field is bad, two options match, or the answer isn't one of them. */
    private static Optional<StudyMaterial.Question> question(JsonNode item) {
        String question = text(item.get("question"), MAX_QUESTION);
        String explanation = withoutSourceLead(text(item.get("explanation"), MAX_EXPLANATION));
        String answer = text(item.get("answer"), MAX_OPTION);
        JsonNode rawOptions = item.get("options");
        if (question == null || explanation == null || answer == null || hasLink(question) || hasLink(explanation)
                || rawOptions == null || !rawOptions.isArray() || rawOptions.size() != OPTIONS) {
            return Optional.empty();
        }
        List<String> cleaned = new ArrayList<>();
        for (JsonNode rawOption : rawOptions) {
            String option = text(rawOption, MAX_OPTION);
            if (option == null || hasLink(option)) {
                return Optional.empty();
            }
            cleaned.add(option);
        }
        // Gemma sometimes writes "A) Mutation" and repeats the list in the question. The page
        // shows its own buttons, so the labels only get in the way. Only stripped when every
        // option has one, so an option that really starts with "A. " is left alone.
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
        if (answerIndex < 0) {
            return Optional.empty();
        }
        return Optional.of(new StudyMaterial.Question(question, List.copyOf(options), answerIndex, explanation));
    }

    /**
     * The same quiz with each question's options in a random order. Gemma puts the right answer
     * third most of the time (19 of 24 in our benchmark), so without this, "always pick C" would
     * score well. Done here instead of asking the model, which can't really pick at random.
     */
    static StudyMaterial shuffled(StudyMaterial material, Random random) {
        List<StudyMaterial.Question> questions = new ArrayList<>();
        for (StudyMaterial.Question question : material.questions()) {
            List<String> options = new ArrayList<>(question.options());
            String answer = options.get(question.answerIndex());
            Collections.shuffle(options, random);
            // options are all different (checked in parse), so indexOf finds the right one
            questions.add(new StudyMaterial.Question(question.question(), List.copyOf(options),
                    options.indexOf(answer), question.explanation()));
        }
        return new StudyMaterial(material.summary(), List.copyOf(questions), material.source());
    }

    /**
     * True if the text has a web address. Links are taken out of everything the model reads, so
     * one in its reply was made up or spelled out to it by an injection, and would send learners
     * somewhere nobody checked (OWASP LLM05). NFKC first, so full-width "ｗｗｗ." counts too.
     */
    static boolean hasLink(String text) {
        return LINK.matcher(Normalizer.normalize(text, Normalizer.Form.NFKC)).find();
    }

    /**
     * A cleaned, non-blank string of at most maxLength characters, or null if it isn't one or has
     * LaTeX in it (then the summary is refused and the model tries again, or the question is dropped).
     */
    static String text(JsonNode node, int maxLength) {
        String cleaned = UntrustedText.field(node, maxLength);
        // after the length check, so the pattern only ever runs on short text
        return cleaned == null || LATEX.matcher(node.textValue()).find() ? null : cleaned;
    }

    /**
     * True if a summary or quiz text has LaTeX in it, by the same rule new replies are checked with.
     * Used by {@link LatexCleanup} on quizzes saved before that check existed. Stored text is at
     * most 1,000 characters (the table's CHECK), so the pattern's backtracking stays small.
     */
    static boolean hasLatex(String text) {
        return text != null && LATEX.matcher(text).find();
    }

    /** True if any text in the material (summary, questions, options, explanations) has LaTeX. */
    static boolean hasLatex(StudyMaterial material) {
        if (hasLatex(material.summary())) {
            return true;
        }
        for (StudyMaterial.Question question : material.questions()) {
            if (hasLatex(question.question()) || hasLatex(question.explanation())
                    || question.options().stream().anyMatch(StudyParser::hasLatex)) {
                return true;
            }
        }
        return false;
    }

    /** The text without a leading "The transcript states that", starting with a capital. */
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

    /**
     * True if the text repeats a run of {@link #ECHO_WORDS} words from our instructions. Small
     * models sometimes answer "The summary should be 2-3 plain sentences..." instead of writing
     * one; the same check catches a video that talked the model into reciting its prompt.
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

    // Long enough that normal sentences about a topic don't match by chance.
    static final int ECHO_WORDS = 6;
    private static final Set<String> INSTRUCTION_RUNS = runs(StudyPrompt.SYSTEM);

    /** Every run of ECHO_WORDS words in the text, for the echo check. */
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

    /** Drops a leading thinking block; see {@link UntrustedText#stripThinking}. */
    static String stripThinking(String text) {
        return UntrustedText.stripThinking(text);
    }
}
