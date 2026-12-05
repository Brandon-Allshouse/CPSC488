package edu.cpsc488.brainfeed.flashcards;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import edu.cpsc488.brainfeed.llm.UntrustedText;

import java.io.IOException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Checks the flashcards the LLM wrote before we save them (OWASP LLM05: model output is untrusted
 * input). The schema makes the shape likely, not certain, so every card is cleaned to one line,
 * length-checked and refused if it has a link, LaTeX or our own instructions in it. Repeats are
 * dropped. A reply with fewer than {@link #MIN_CARDS} good cards is refused, so the generator
 * asks once more.
 *
 * <p>The link, LaTeX and "the transcript says" rules are the same as StudyParser's, copied rather
 * than shared because that class is the summary's and changes with its prompt.
 */
final class FlashcardParser {

    // The schema asks for 6-10. A few dropped for repeats or bad text still leaves a useful set;
    // fewer than this isn't worth saving as the one shared set.
    static final int MIN_CARDS = 4;
    static final int MAX_CARDS = 10;
    // The prompt asks for 12 and 30 words; these leave room for long words without letting a
    // paragraph through. The same numbers are CHECKs on the flashcards table.
    static final int MAX_FRONT = 150;
    static final int MAX_BACK = 300;

    private static final ObjectMapper MAPPER = new ObjectMapper();
    // Only unmistakable addresses: a bare "evil.com" can't be told apart from "Node.js" or "e.g."
    private static final Pattern LINK = Pattern.compile("(?i)https?://|\\bwww\\.");
    // A backslash command, or $...$ holding a backslash, a brace or a control character. Checked
    // on the raw string, since JSON reads the "\f" of "\frac" as a form feed.
    private static final Pattern LATEX = Pattern.compile("\\\\[A-Za-z]{2,}|\\$[^$]*[\\\\{}\\p{Cc}][^$]*\\$");
    // "Front: Photosynthesis", "Q: ...", "Answer - ..." when the model labels its own fields
    private static final Pattern LABEL = Pattern.compile("(?i)^(?:front|back|term|definition|question|answer|q|a)\\s*[:\\-–]\\s+");
    // "The video says that ..." / "According to the article, ..." at the start of a back
    private static final Pattern SOURCE_LEAD = Pattern.compile("(?i)^(?:(?:the|this) (?:video|transcript|description|"
            + "speaker|lesson|article|text|source) (?:states|says|mentions|explains|notes|shows|describes|teaches) that"
            + "|according to (?:the|this) (?:video|transcript|description|speaker|lesson|article|text|source)),?\\s+");
    // For spotting the same card twice: case, spacing and end marks don't make two fronts different.
    private static final Pattern KEY_TRIM = Pattern.compile("[^a-z0-9]+");

    /** One checked card. Both sides are plain text on one line. */
    record Card(String front, String back) {
    }

    /** Static helpers only. */
    private FlashcardParser() {
    }

    /**
     * The model's JSON as cards, bad ones dropped, at most {@link #MAX_CARDS}. Empty if the JSON is
     * broken or fewer than {@link #MIN_CARDS} cards survive.
     */
    static Optional<List<Card>> parse(String json) {
        JsonNode root;
        try {
            root = MAPPER.readTree(json == null ? "" : UntrustedText.stripThinking(json));
        } catch (IOException e) {
            return Optional.empty();
        }
        if (root == null || !root.isObject() || !root.path("cards").isArray()) {
            return Optional.empty();
        }
        List<Card> cards = new ArrayList<>();
        Set<String> fronts = new HashSet<>();
        Set<String> backs = new HashSet<>();
        for (JsonNode item : root.path("cards")) {
            Optional<Card> card = card(item);
            // the same term twice, or two terms with the same answer, is one card's worth of study
            if (card.isPresent() && fronts.add(key(card.get().front())) && backs.add(key(card.get().back()))) {
                cards.add(card.get());
            }
            if (cards.size() == MAX_CARDS) {
                break;
            }
        }
        return cards.size() < MIN_CARDS ? Optional.empty() : Optional.of(List.copyOf(cards));
    }

    /** One card, or empty if either side is missing, too long, unsafe, or the back just repeats the front. */
    static Optional<Card> card(JsonNode item) {
        if (item == null || !item.isObject()) {
            return Optional.empty();
        }
        String front = side(item.get("front"), MAX_FRONT);
        String back = side(item.get("back"), MAX_BACK);
        if (front == null || back == null) {
            return Optional.empty();
        }
        back = withoutSourceLead(back);
        if (key(front).isEmpty() || key(front).equals(key(back)) || echoesInstructions(front) || echoesInstructions(back)) {
            return Optional.empty();
        }
        return Optional.of(new Card(front, back));
    }

    /**
     * A cleaned, non-blank side of at most maxLength characters without its "Front:" label, or
     * null if it isn't one or has a link or LaTeX in it.
     */
    static String side(JsonNode node, int maxLength) {
        String cleaned = UntrustedText.field(node, maxLength);
        // after the length check, so the patterns only ever run on short text
        if (cleaned == null || LATEX.matcher(node.textValue()).find() || hasLink(cleaned)) {
            return null;
        }
        String unlabeled = LABEL.matcher(cleaned).replaceFirst("").strip();
        return unlabeled.isEmpty() ? null : unlabeled;
    }

    /**
     * True if the text has a web address. Links never reach the model (UntrustedText removes them),
     * so one in a reply was made up or spelled out by an injection. NFKC first, so full-width
     * "ｗｗｗ." counts too.
     */
    static boolean hasLink(String text) {
        return LINK.matcher(Normalizer.normalize(text, Normalizer.Form.NFKC)).find();
    }

    /** The text without a leading "The video says that", starting with a capital. */
    static String withoutSourceLead(String text) {
        String rest = SOURCE_LEAD.matcher(text).replaceFirst("");
        if (rest.equals(text) || rest.isEmpty()) {
            return text;
        }
        return rest.substring(0, 1).toUpperCase(Locale.ROOT) + rest.substring(1);
    }

    /** The form two sides are compared in: lower-case letters and digits only. */
    static String key(String text) {
        return KEY_TRIM.matcher(text.toLowerCase(Locale.ROOT)).replaceAll("");
    }

    // Long enough that normal sentences about a topic don't match by chance.
    static final int ECHO_WORDS = 6;
    private static final Set<String> INSTRUCTION_RUNS = runs(FlashcardPrompt.SYSTEM);

    /**
     * True if the text repeats a run of {@link #ECHO_WORDS} words from our instructions: the model
     * reciting its prompt instead of writing a card, or a source that talked it into doing so.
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
