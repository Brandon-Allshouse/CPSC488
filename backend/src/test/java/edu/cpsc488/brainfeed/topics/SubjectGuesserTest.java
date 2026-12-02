package edu.cpsc488.brainfeed.topics;

import edu.cpsc488.brainfeed.feed.Topic;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

// Guessing where a new topic goes from its words, before the AI review places it for sure.
class SubjectGuesserTest {

    static final List<Topic> CATALOG = List.of(
            new Topic(1, "Math", null, false),
            new Topic(2, "Space", null, false),
            new Topic(3, "Chemistry", null, false),
            new Topic(4, "Programming", null, false),
            new Topic(5, "Explore", null, false),
            new Topic(6, "Cybersecurity", null, false),
            new Topic(7, "History", null, false),
            new Topic(8, "Languages", null, false),
            new Topic(9, "Information Technology", null, false),
            new Topic(10, "Chemical Reactions", 3, false),
            new Topic(11, "Baking Bread", 5, true),
            new Topic(12, "Security Certifications", 6, false),
            new Topic(13, "Spanish", 8, false),
            new Topic(14, "Calculus", 1, false),
            new Topic(15, "DevOps", 9, false),
            new Topic(16, "Comets", 2, true),
            new Topic(17, "Network Security", 6, false));

    private static String guess(String name) {
        return SubjectGuesser.guess(name, CATALOG).map(Topic::name).orElse(null);
    }

    @Test
    void keywordsPickTheSubject() {
        assertEquals("Space", guess("Black Holes"));
        assertEquals("Space", guess("Mars"));
        assertEquals("Math", guess("Matrices"));
        assertEquals("Programming", guess("Rust"));
        assertEquals("Programming", guess("C++"));
        assertEquals("Cybersecurity", guess("Phishing"));
    }

    @Test
    void securityExamNamesGoStraightToSecurityCertifications() {
        // these share no words with the field, which is how CISSP ended up in Business
        assertEquals("Security Certifications", guess("CISSP"));
        assertEquals("Security Certifications", guess("CompTIA Security+"));
        assertEquals("Security Certifications", guess("Isc2 Cgrc"));
        assertEquals("Security Certifications", guess("OSCP Certificate"));
        assertEquals("DevOps", guess("Kubernetes"));
    }

    @Test
    void theLastWordCountsFirst() {
        // "French" is a language keyword, but the French Revolution is history
        assertEquals("History", guess("French Revolution"));
    }

    @Test
    void aSubjectNarrowsToASubSubjectThatSharesAWord() {
        assertEquals("Spanish", guess("Spanish Verbs"));
        assertEquals("Calculus", guess("Calculus 3"));
    }

    @Test
    void aWordInSeveralSubSubjectsStaysAtTheSubject() {
        // "security" is in Network Security and Security Certifications, so it says nothing about which
        assertEquals("Cybersecurity", guess("Security Basics"));
    }

    @Test
    void aWordSharedWithAnExistingTopicPicksItsPlace() {
        assertEquals("Chemical Reactions", guess("Organic Reactions"));
    }

    @Test
    void typedTopicsAreNeverWhereANewOneGoes() {
        // "Comet Tails" shares "comet" with a typed topic: it goes to that topic's subject, not under it
        assertEquals("Space", guess("Comet Tails"));
    }

    @Test
    void aMissingSubSubjectIsSkipped() {
        // without Security Certifications in the catalog, a cert falls back to the other rules
        List<Topic> noCerts = CATALOG.stream().filter(t -> t.id() != 12).toList();
        assertEquals("Explore", SubjectGuesser.guess("CISSP", noCerts).map(Topic::name).orElse(null));
    }

    @Test
    void topicsInExploreDoNotCount() {
        // "Bread" is in Baking Bread, but that one was never placed, so it says nothing
        assertEquals("Explore", guess("Sourdough Bread"));
    }

    @Test
    void anythingElseGoesToExplore() {
        assertEquals("Explore", guess("Knitting"));
    }

    @Test
    void onlySubjectsInTheCatalogAreUsed() {
        // Geography is in the keyword list but not in this catalog
        assertEquals("Explore", guess("Volcano Capitals"));
        assertNull(SubjectGuesser.guess("Knitting", List.of(new Topic(1, "Math", null, false))).orElse(null));
        assertEquals(Optional.empty(), SubjectGuesser.guess("Knitting", List.of()));
    }

    @Test
    void aCatalogNameWithARepeatedWordDoesNotBreakGuessing() {
        // Someone can add "Bora Bora". It used to throw on every add that got this far.
        List<Topic> catalog = List.of(new Topic(3, "Chemistry", null, false), new Topic(5, "Explore", null, false),
                new Topic(11, "Bora Bora", 3, true), new Topic(10, "Chemical Reactions", 3, false));
        assertEquals("Chemistry", SubjectGuesser.guess("Bora Lagoon", catalog).map(Topic::name).orElse(null));
        assertEquals("Explore", SubjectGuesser.guess("Knitting", catalog).map(Topic::name).orElse(null));
    }

    @Test
    void noKeywordPointsToTwoPlaces() {
        // otherwise the guess would depend on map order
        Map<String, String> seen = new HashMap<>();
        for (Map<String, Set<String>> keywords : List.of(SubjectGuesser.KEYWORDS, SubjectGuesser.SUB_KEYWORDS)) {
            for (Map.Entry<String, Set<String>> entry : keywords.entrySet()) {
                for (String word : entry.getValue()) {
                    String before = seen.put(word, entry.getKey());
                    assertNull(before, word + " is in " + before + " and " + entry.getKey());
                }
            }
        }
    }

    @Test
    void keywordsAreInTheFormNamesAreComparedIn() {
        // names are compared lowercase and singular, so "Kubernetes" has to be listed as "kubernete".
        // A word in any other form never matches anything.
        List<String> neverMatch = new java.util.ArrayList<>();
        for (Map<String, Set<String>> keywords : List.of(SubjectGuesser.KEYWORDS, SubjectGuesser.SUB_KEYWORDS)) {
            for (Set<String> words : keywords.values()) {
                words.stream().filter(word -> !word.equals(TopicNames.singularKey(word))).forEach(neverMatch::add);
            }
        }
        assertEquals(List.of(), neverMatch);
    }
}
