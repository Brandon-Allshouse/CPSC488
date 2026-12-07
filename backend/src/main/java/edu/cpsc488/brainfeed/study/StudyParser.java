package edu.cpsc488.brainfeed.study;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import edu.cpsc488.brainfeed.llm.UntrustedText;
import edu.cpsc488.brainfeed.study.StudyMaterial.Question;
import edu.cpsc488.brainfeed.study.StudyMaterial.Type;

import java.io.IOException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Checks what the LLM wrote before we save it. The schema in {@link StudyPrompt} makes the shape
 * likely but not guaranteed, and small models still slip up, so we treat the output like any
 * other untrusted input: every field is cleaned and length-checked, and a question is only kept if
 * its answer matches one of its options exactly. A quiz with a wrong answer key is worse than none.
 *
 * <p>Three kinds of question come back, all in one JSON shape (see {@link StudyPrompt#SCHEMA}):
 * multiple choice, fill in the blank (a sentence with one blank and 4 short options), and true/false,
 * which the model writes as a true statement and a false version of it. We pick which of the two
 * the learner sees, so the right answer is "False" as often as "True" (see {@link #parse(String, Random)}).
 */
final class StudyParser {

    static final int MAX_SUMMARY = 1000;
    static final int MAX_QUESTION = 300;
    static final int MAX_OPTION = 200;
    static final int MAX_EXPLANATION = 500;
    // A word-bank option is a word or a short term. Longer ones read as multiple choice with a gap
    // in it. Asked for 1-3 words, gemma4 still wrote terms like "square root of the sample size"
    // (6 words) that work fine in the blank, so the limit is a little looser than the prompt.
    static final int MAX_BLANK_OPTION = 40;
    static final int MAX_BLANK_WORDS = 6;
    static final int OPTIONS = StudyMaterial.OPTIONS;
    static final int MAX_QUESTIONS = StudyMaterial.MAX_QUESTIONS;
    static final int MIN_QUESTIONS = StudyMaterial.MIN_QUESTIONS;
    static final String BLANK = StudyMaterial.BLANK;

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
    // A blank as models write it: "___", "_____" or our own "____". Two underscores or more, so a
    // snake_case name in a programming question isn't taken for one.
    private static final Pattern BLANK_RUN = Pattern.compile("_{2,}");
    // How a question starts. A true/false statement that starts like this was written as a question.
    private static final Pattern QUESTION_START = Pattern.compile("(?i)^(?:what|which|who|whom|whose|when|where|why|"
            + "how|is|are|was|were|do|does|did|can|could|will|would|should|true or false)\\b");
    // A sentence ending inside the text: ". The", "! It", "? So". A statement must be one sentence
    // so "True" or "False" is about one claim, not two. The word before the stop needs two lower
    // case letters, so "U.S. Army" and "Dr. Smith" aren't taken for two sentences.
    private static final Pattern SENTENCE_BREAK = Pattern.compile("[a-z]{2}[.!?]\\s+[A-Z]");
    // Leading articles and anything but letters and digits, for the near-duplicate option check.
    private static final Pattern ARTICLE = Pattern.compile("^(?:the|a|an) ");
    private static final Pattern NOT_ALNUM = Pattern.compile("[^\\p{L}\\p{N}]+");
    private static final Pattern NEGATIVE = Pattern.compile("[-−](?=\\d)");

    /** Static helpers only. */
    private StudyParser() {
    }

    /**
     * A question as parsed, before we pick which statement a true/false question shows. For the
     * other kinds {@code falseStatement} is null and {@code question} is final already. For
     * true/false, {@code question} holds the true statement, answered "True".
     */
    private record Draft(Question question, String falseStatement) {
    }

    /** {@link #parse(String, Random)} with an unseeded Random. For tests and tools that don't care which statement shows. */
    static Optional<StudyMaterial> parse(String json) {
        return parse(json, new Random());
    }

    /**
     * Turns the model's JSON into study material. Bad questions are dropped, and so is a question
     * on the same fact as an earlier one ({@link #sameFact}). Returns empty when the JSON is broken,
     * the summary is missing, or fewer than {@link #MIN_QUESTIONS} questions survived, so the
     * generator asks again.
     *
     * <p>Each true/false question shows either its true statement or its false one. The model
     * can't be trusted to balance them itself (small models say "True" far more often), so
     * {@code random} decides: half of a quiz's true/false questions are false, and with an odd
     * count the spare one is a coin flip. With two or more, a quiz always has one of each.
     */
    static Optional<StudyMaterial> parse(String json, Random random) {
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
        List<Draft> drafts = new ArrayList<>();
        for (JsonNode item : root.path("questions")) {
            Optional<Draft> draft = question(item);
            // the same fact twice would score twice for one thing learned
            if (draft.isPresent() && drafts.stream().noneMatch(d -> sameFact(d.question(), draft.get().question()))) {
                drafts.add(draft.get());
            }
            if (drafts.size() == MAX_QUESTIONS) {
                break;
            }
        }
        if (drafts.size() < MIN_QUESTIONS) {
            return Optional.empty();
        }
        return Optional.of(new StudyMaterial(summary, finish(drafts, random)));
    }

    /** The drafts as saved questions, each true/false one showing the statement {@link #truths} picked. */
    private static List<Question> finish(List<Draft> drafts, Random random) {
        int trueFalse = (int) drafts.stream().filter(d -> d.falseStatement() != null).count();
        Iterator<Boolean> shown = truths(trueFalse, random).iterator();
        List<Question> questions = new ArrayList<>();
        for (Draft draft : drafts) {
            Question q = draft.question();
            if (draft.falseStatement() == null || shown.next()) {
                questions.add(q);
            } else {
                questions.add(new Question(draft.falseStatement(), StudyMaterial.TRUE_FALSE, 1, q.explanation(),
                        Type.TRUE_FALSE));
            }
        }
        return List.copyOf(questions);
    }

    /** Whether each of {@code count} true/false questions shows its true statement: half each way, in random order. */
    static List<Boolean> truths(int count, Random random) {
        List<Boolean> truths = new ArrayList<>();
        for (int i = 0; i < count / 2; i++) {
            truths.add(true);
            truths.add(false);
        }
        if (count % 2 == 1) {
            truths.add(random.nextBoolean());
        }
        Collections.shuffle(truths, random);
        return truths;
    }

    /**
     * True if two questions ask about the same fact: the same question, or right answers where one
     * is the other or has it inside as whole words ("A 2D plane" and "Extend it to a 2D plane").
     * Asked for 5, gemma4 sometimes asks one thing twice in other words (1 of 6 videos in our
     * check), and the answers give it away. A one-word answer only counts when it's the same, so
     * "2" doesn't match "2x" or "12 - 2". A true/false question's "answer" is its statement, since
     * "True" says nothing about the fact.
     */
    static boolean sameFact(Question a, Question b) {
        if (optionKey(a.question()).equals(optionKey(b.question()))) {
            return true;
        }
        List<String> first = List.of(optionKey(answerText(a)).split("\\s+"));
        List<String> second = List.of(optionKey(answerText(b)).split("\\s+"));
        List<String> shorter = first.size() <= second.size() ? first : second;
        List<String> longer = shorter == first ? second : first;
        return shorter.equals(longer) || (shorter.size() >= 2 && Collections.indexOfSubList(longer, shorter) >= 0);
    }

    /** The text a question's right answer stands for: its right option, or a true/false question's statement. */
    private static String answerText(Question q) {
        return q.type() == Type.TRUE_FALSE ? q.question() : q.options().get(q.answerIndex());
    }

    /**
     * An older, shorter quiz with new questions added after its own, up to {@link #MAX_QUESTIONS}.
     * The saved questions keep their places, because quiz_attempts and missed_question_clears point
     * at a question by its place in the list: answers already given still mean the same question.
     * New questions on a fact the quiz already asks about are skipped. The summary and source stay.
     */
    static StudyMaterial toppedUp(StudyMaterial saved, StudyMaterial fresh) {
        List<Question> questions = new ArrayList<>(saved.questions());
        for (Question question : fresh.questions()) {
            if (questions.size() >= MAX_QUESTIONS) {
                break;
            }
            if (questions.stream().noneMatch(q -> sameFact(q, question))) {
                questions.add(question);
            }
        }
        return new StudyMaterial(saved.summary(), List.copyOf(questions), saved.source());
    }

    /**
     * One question, or empty if any field is bad. A missing type is multiple choice, the only kind
     * there was before types; an unknown one drops the question.
     */
    private static Optional<Draft> question(JsonNode item) {
        Type type;
        try {
            JsonNode rawType = item.get("type");
            type = Type.fromValue(rawType == null || rawType.isNull() ? null : rawType.asText());
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
        String question = text(item.get("question"), MAX_QUESTION);
        String explanation = withoutSourceLead(text(item.get("explanation"), MAX_EXPLANATION));
        String answer = text(item.get("answer"), MAX_OPTION);
        JsonNode rawOptions = item.get("options");
        // A true/false question's own question field is a placeholder ("Which is true?"), so it
        // may be missing; its statements are its options.
        boolean needsQuestion = type != Type.TRUE_FALSE;
        if ((needsQuestion && (question == null || hasLink(question))) || explanation == null || answer == null
                || hasLink(explanation) || rawOptions == null || !rawOptions.isArray()
                || rawOptions.size() != type.options()) {
            return Optional.empty();
        }
        List<String> options = new ArrayList<>();
        for (JsonNode rawOption : rawOptions) {
            String option = text(rawOption, MAX_OPTION);
            if (option == null || hasLink(option)) {
                return Optional.empty();
            }
            options.add(option);
        }
        // Gemma sometimes writes "A) Mutation" and repeats the list in the question. The page
        // shows its own buttons, so the labels only get in the way. Only stripped when every
        // option has one, so an option that really starts with "A. " is left alone.
        if (options.stream().allMatch(option -> OPTION_LABEL.matcher(option).find())) {
            options.replaceAll(option -> OPTION_LABEL.matcher(option).replaceFirst("").strip());
            answer = OPTION_LABEL.matcher(answer).replaceFirst("");
            if (question != null) {
                question = LISTED_OPTIONS.matcher(question).replaceFirst("");
            }
        }
        int answerIndex = answerIndex(options, answer);
        if (answerIndex < 0) {
            return Optional.empty();
        }
        return switch (type) {
            case MULTIPLE_CHOICE -> multipleChoice(question, options, answerIndex, explanation);
            case FILL_BLANK -> fillBlank(question, options, answerIndex, explanation);
            case TRUE_FALSE -> trueFalse(options, answerIndex, explanation);
        };
    }

    /**
     * Where the answer is among the options, or -1 if it isn't one of them or two options are the
     * same or nearly so ({@link #nearKey}): two options that read alike make a question unanswerable.
     */
    private static int answerIndex(List<String> options, String answer) {
        Set<String> seen = new HashSet<>();
        int answerIndex = -1;
        for (int i = 0; i < options.size(); i++) {
            String option = options.get(i);
            if (option.isEmpty() || !seen.add(nearKey(option))) {
                return -1;
            }
            if (optionKey(option).equals(optionKey(answer))) {
                answerIndex = i;
            }
        }
        return answerIndex;
    }

    /**
     * A multiple-choice question, unless the stem already says the answer ("Which organelle, the
     * mitochondria, makes energy?"). Only answers with 3 letters or more are checked, so a math
     * question like "If 2x = 4, what is x?" with the answer "2" stays.
     */
    private static Optional<Draft> multipleChoice(String question, List<String> options, int answerIndex,
                                                  String explanation) {
        String answer = options.get(answerIndex);
        if (answer.codePoints().filter(Character::isLetter).count() >= 3 && containsWords(question, answer)) {
            return Optional.empty();
        }
        return Optional.of(new Draft(new Question(question, List.copyOf(options), answerIndex, explanation), null));
    }

    /**
     * A fill-in-the-blank question: exactly one blank (written as {@link #BLANK} from here on), some
     * words around it, short options, and an answer the rest of the sentence doesn't already say.
     */
    private static Optional<Draft> fillBlank(String question, List<String> options, int answerIndex,
                                             String explanation) {
        Matcher blanks = BLANK_RUN.matcher(question);
        int count = 0;
        while (blanks.find()) {
            count++;
        }
        if (count != 1) {
            return Optional.empty();
        }
        String sentence = BLANK_RUN.matcher(question).replaceFirst(BLANK);
        String around = sentence.replace(BLANK, " ");
        if (words(around).length < 3) {
            return Optional.empty();
        }
        for (String option : options) {
            // words as letters and digits, so "y = a(x - h)^2 + k" is 6 words, not 7 pieces
            if (option.length() > MAX_BLANK_OPTION || words(option).length > MAX_BLANK_WORDS
                    || option.contains("_")) {
                return Optional.empty();
            }
        }
        if (containsWords(around, options.get(answerIndex))) {
            return Optional.empty();
        }
        return Optional.of(new Draft(new Question(sentence, List.copyOf(options), answerIndex, explanation,
                Type.FILL_BLANK), null));
    }

    /**
     * A true/false question from the model's two statements, the right one being the true one. Both
     * must be single declarative sentences (not questions), so "True" or "False" answers one claim.
     */
    private static Optional<Draft> trueFalse(List<String> statements, int trueIndex, String explanation) {
        for (String statement : statements) {
            if (!isStatement(statement) || hasLink(statement) || statement.length() > MAX_QUESTION) {
                return Optional.empty();
            }
        }
        String trueStatement = statements.get(trueIndex);
        String falseStatement = statements.get(1 - trueIndex);
        return Optional.of(new Draft(new Question(trueStatement, StudyMaterial.TRUE_FALSE, 0, explanation,
                Type.TRUE_FALSE), falseStatement));
    }

    /**
     * True if the text reads as one declarative sentence: no question mark, not opening like a
     * question, no second sentence, no blank, and at least 3 words.
     */
    static boolean isStatement(String text) {
        return !text.contains("?") && !QUESTION_START.matcher(text).find() && !SENTENCE_BREAK.matcher(text).find()
                && !BLANK_RUN.matcher(text).find() && words(text).length >= 3;
    }

    /** True if {@code phrase}'s words appear in {@code text} in a row, as whole words, ignoring case. */
    static boolean containsWords(String text, String phrase) {
        List<String> haystack = List.of(words(text));
        List<String> needle = List.of(words(phrase));
        return !needle.isEmpty() && Collections.indexOfSubList(haystack, needle) >= 0;
    }

    /**
     * The form options are compared in to catch near-duplicates: lower case, letters and digits
     * only, no leading "the"/"a"/"an" and no plural "s" on longer words. "The mitochondria" and
     * "Mitochondria", or "Cell" and "cells.", come out the same.
     */
    static String nearKey(String option) {
        // a minus sign before a number counts, so "-2" and "2" stay different options
        // and an apostrophe joins its word, so "cell's" and "cells" match
        String signed = NEGATIVE.matcher(option.toLowerCase(Locale.ROOT)).replaceAll(" minus ").replaceAll("['’]", "");
        String spaced = NOT_ALNUM.matcher(signed).replaceAll(" ").strip();
        String bare = ARTICLE.matcher(spaced).replaceFirst("");
        StringBuilder key = new StringBuilder();
        for (String word : bare.split(" ")) {
            key.append(word.length() >= 4 && word.endsWith("s") ? word.substring(0, word.length() - 1) : word).append(' ');
        }
        return key.toString().strip();
    }

    /**
     * The same quiz with the options of each multiple-choice and fill-in-the-blank question in a
     * random order. Gemma puts the right answer third most of the time (19 of 24 in our benchmark),
     * so without this, "always pick C" would score well. Done here instead of asking the model,
     * which can't really pick at random. True/false keeps True first: a learner expects it there.
     */
    static StudyMaterial shuffled(StudyMaterial material, Random random) {
        List<Question> questions = new ArrayList<>();
        for (Question question : material.questions()) {
            if (question.type() == Type.TRUE_FALSE) {
                questions.add(question);
                continue;
            }
            List<String> options = new ArrayList<>(question.options());
            String answer = options.get(question.answerIndex());
            Collections.shuffle(options, random);
            // options are all different (checked in parse), so indexOf finds the right one
            questions.add(new Question(question.question(), List.copyOf(options), options.indexOf(answer),
                    question.explanation(), question.type()));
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
        for (Question question : material.questions()) {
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
