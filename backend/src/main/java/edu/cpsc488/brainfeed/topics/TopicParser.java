package edu.cpsc488.brainfeed.topics;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import edu.cpsc488.brainfeed.llm.UntrustedText;

import java.io.IOException;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Checks the model's review of a topic. A subject it names may become a new subject everyone
 * sees, and its search query goes to YouTube, so both are held to a tight format: letters,
 * digits, spaces and a few punctuation marks, starting with a letter or digit, and short.
 * Anything else is dropped rather than fixed up.
 */
final class TopicParser {

    /**
     * The model's review, cleaned. subject, subSubject and searchQuery are null when the model
     * wrote something unusable (or, for subSubject, nothing); the topic then just stays where it
     * is, or goes straight under the subject. subSubject is only ever matched against seeded
     * sub-subjects, never created.
     */
    record Review(boolean harmful, String subject, String subSubject, String searchQuery) {
        /** No sub-subject. */
        Review(boolean harmful, String subject, String searchQuery) {
            this(harmful, subject, null, searchQuery);
        }
    }

    // A subject or sub-subject the model names. Existing ones can be long ("Governance Risk and
    // Compliance"), so this is only a sanity cap; a NEW subject is held to the two below
    // (isNewSubjectName), since that one is shown to everyone.
    static final int MAX_NAME = 50;
    static final int MAX_SUBJECT = 30;
    static final int MAX_SUBJECT_WORDS = 3;
    static final int MAX_QUERY = 80;

    // Letters and digits in any language, plus spaces and & ' . , + # ( ) / : -
    // No < > " ` so a name can't look like markup or break out of our prompt's tags later.
    static final Pattern NAME = Pattern.compile("^[\\p{L}\\p{N}][\\p{L}\\p{N} &'.,+#()/:-]*$");
    static final Pattern QUERY = Pattern.compile("^[\\p{L}\\p{N}][\\p{L}\\p{N} &'.,+#:/-]{2,}$");

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** Static helpers only. */
    private TopicParser() {
    }

    /**
     * The review in the model's reply, or empty if the JSON is broken or "harmful" isn't a real
     * true/false. That field decides whether a topic is removed, so it's never guessed.
     */
    static Optional<Review> parse(String json) {
        JsonNode root;
        try {
            root = MAPPER.readTree(json == null ? "" : UntrustedText.stripThinking(json));
        } catch (IOException e) {
            return Optional.empty();
        }
        if (root == null || !root.isObject() || !root.path("harmful").isBoolean()) {
            return Optional.empty();
        }
        String subject = name(root.get("subject"), MAX_NAME);
        // Optional: an empty string (or leaving it out) means "straight under the subject".
        String subSubject = name(root.get("subSubject"), MAX_NAME);
        String text = UntrustedText.field(root.get("searchQuery"), MAX_QUERY);
        String query = isQuery(text) ? text : null;
        return Optional.of(new Review(root.get("harmful").booleanValue(), subject, subSubject, query));
    }

    /**
     * True if the model may make a new subject with this name: a broad field, not a sentence.
     * Everyone sees it, so it has to pass the same rules as a name a person types (no / : ( ) ,),
     * or a prompt injection could make a subject called "http://evil.example".
     */
    static boolean isNewSubjectName(String name) {
        return name.length() <= MAX_SUBJECT && name.split(" ").length <= MAX_SUBJECT_WORDS
                && TopicNames.check(name).ok();
    }

    // The query fills the feed with YouTube results for everyone following the topic, so a
    // model talked into "sexy biology" is refused like a typed name would be.
    private static boolean isQuery(String text) {
        return text != null && QUERY.matcher(text).matches() && !TopicDenylist.blocks(text);
    }

    /** A cleaned topic or subject name, or null if it doesn't fit the format. */
    static String name(JsonNode node, int maxLength) {
        String text = UntrustedText.field(node, maxLength);
        return text != null && NAME.matcher(text).matches() ? text : null;
    }

    /** The given search, or "<name> explained" if it's unusable (null included). */
    static String query(JsonNode node, String name) {
        String text = UntrustedText.field(node, MAX_QUERY);
        if (isQuery(text)) {
            return text;
        }
        String fallback = name + " explained";
        return QUERY.matcher(fallback).matches() ? fallback : name;
    }

    /** How names are compared for uniqueness: ignoring case and spacing, like the database's lower(name) index. */
    static String key(String name) {
        return UntrustedText.oneLine(name).toLowerCase(Locale.ROOT);
    }
}
