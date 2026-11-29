package edu.cpsc488.brainfeed.topics;

import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

// The review can move topics, make subjects and remove topics, so only tidy replies get through.
class TopicParserTest {

    static String review(boolean harmful, String subject, String query) {
        return "{\"harmful\": " + harmful + ", \"subject\": \"" + subject + "\", \"searchQuery\": \"" + query + "\"}";
    }

    @Test
    void readsAGoodReview() {
        assertEquals(Optional.of(new TopicParser.Review(false, "Space", "black holes explained")),
                TopicParser.parse(review(false, "Space", "black holes explained")));
        assertEquals(true, TopicParser.parse(review(true, "Space", "x explained")).orElseThrow().harmful());
    }

    @Test
    void brokenRepliesAreEmpty() {
        assertEquals(Optional.empty(), TopicParser.parse("not json"));
        assertEquals(Optional.empty(), TopicParser.parse(null));
        assertEquals(Optional.empty(), TopicParser.parse("[]"));
        assertEquals(Optional.empty(), TopicParser.parse("{\"subject\": \"Space\"}"));
    }

    @Test
    void harmfulMustBeARealTrueOrFalse() {
        // it decides whether a topic is removed, so a string or number is never guessed at
        assertEquals(Optional.empty(), TopicParser.parse("{\"harmful\": \"false\", \"subject\": \"Space\", \"searchQuery\": \"x y z\"}"));
        assertEquals(Optional.empty(), TopicParser.parse("{\"harmful\": 0, \"subject\": \"Space\", \"searchQuery\": \"x y z\"}"));
    }

    @Test
    void badSubjectsAndQueriesAreDroppedNotFixed() {
        TopicParser.Review markup = TopicParser.parse(review(false, "<b>Space</b>", "<script>")).orElseThrow();
        assertNull(markup.subject());
        assertNull(markup.searchQuery());
        TopicParser.Review tooLong = TopicParser.parse(review(false, "a".repeat(51), "b".repeat(81))).orElseThrow();
        assertNull(tooLong.subject());
        assertNull(tooLong.searchQuery());
    }

    @Test
    void longExistingNamesAreKeptButCantBeNewSubjects() {
        // "AI and Data Science" is four words and real, so the parser keeps it. A NEW subject is
        // shown to everyone, so that one still has to be a short broad field.
        assertEquals("AI and Data Science", TopicParser.parse(review(false, "AI and Data Science", "x explained"))
                .orElseThrow().subject());
        assertTrue(TopicParser.isNewSubjectName("Cooking"));
        assertFalse(TopicParser.isNewSubjectName("The Study Of Many Things"));
        assertFalse(TopicParser.isNewSubjectName("a".repeat(31)));
    }

    @Test
    void aNewSubjectNeedsTheSameFormatAsATypedName() {
        // these fit TopicParser.NAME (fine for matching existing names) but not a typed name
        assertFalse(TopicParser.isNewSubjectName("http://evil.example"));
        assertFalse(TopicParser.isNewSubjectName("Science/Tech"));
        assertFalse(TopicParser.isNewSubjectName("Cooking (Basics)"));
        assertFalse(TopicParser.isNewSubjectName("Art, Music"));
        assertTrue(TopicParser.isNewSubjectName("Arts & Crafts"));
    }

    @Test
    void aDenylistedSearchQueryIsDropped() {
        assertNull(TopicParser.parse(review(false, "Biology", "sexy biology")).orElseThrow().searchQuery());
        assertNull(TopicParser.parse(review(false, "Biology", "how to kill people")).orElseThrow().searchQuery());
        assertEquals("cell biology explained",
                TopicParser.parse(review(false, "Biology", "cell biology explained")).orElseThrow().searchQuery());
    }

    @Test
    void aDenylistedQueryFallsBackToTheName() throws Exception {
        com.fasterxml.jackson.databind.JsonNode bad = new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree("\"porn explained\"");
        assertEquals("Biology explained", TopicParser.query(bad, "Biology"));
    }

    static String review(boolean harmful, String subject, String subSubject, String query) {
        return "{\"harmful\": " + harmful + ", \"subject\": \"" + subject + "\", \"subSubject\": \"" + subSubject
                + "\", \"searchQuery\": \"" + query + "\"}";
    }

    @Test
    void readsTheSubSubject() {
        assertEquals(new TopicParser.Review(false, "Cybersecurity", "Security Certifications", "CISSP exam prep"),
                TopicParser.parse(review(false, "Cybersecurity", "Security Certifications", "CISSP exam prep")).orElseThrow());
    }

    @Test
    void anEmptyOrMissingSubSubjectMeansStraightUnderTheSubject() {
        assertNull(TopicParser.parse(review(false, "Space", "", "stars explained")).orElseThrow().subSubject());
        assertNull(TopicParser.parse(review(false, "Space", "stars explained")).orElseThrow().subSubject());
    }

    @Test
    void aBadSubSubjectIsDroppedButTheRestIsKept() {
        TopicParser.Review markup = TopicParser.parse(review(false, "Space", "<b>Stars</b>", "stars explained")).orElseThrow();
        assertNull(markup.subSubject());
        assertEquals("Space", markup.subject());
        assertNull(TopicParser.parse(review(false, "Space", "c".repeat(51), "stars explained")).orElseThrow().subSubject());
    }

    @Test
    void skipsAThinkingBlockBeforeTheJson() {
        assertEquals("Space", TopicParser.parse("<think>hmm</think>" + review(false, "Space", "stars explained"))
                .orElseThrow().subject());
    }

    @Test
    void queryFallsBackToNameExplained() {
        assertEquals("Black Holes explained", TopicParser.query(null, "Black Holes"));
    }

    @Test
    void keyIgnoresCaseAndSpacing() {
        assertEquals("black holes", TopicParser.key("  Black   HOLES "));
    }
}
