package edu.cpsc488.brainfeed.reading;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

// Cleaning Wikipedia extracts into the plain short text shown as a Quick read.
class ReadingTextTest {

    private static final String SENTENCE = "This sentence is here to make the text long enough to keep. ";

    @Test
    void removesLeftoverPronunciationBrackets() {
        String text = ReadingText.extract("Linux ( LIN-uuks) is a family of operating systems. Calculus (; ) studies change. "
                + "Lambda calculus (also written as λ-calculus) is a formal system.");
        assertTrue(text.startsWith("Linux is a family of operating systems. Calculus studies change."), text);
        // real brackets stay
        assertTrue(text.contains("(also written as λ-calculus)"));
    }

    @Test
    void removesInvisibleAndDirectionCharacters() {
        String text = ReadingText.extract("Extreme⁠ weather​ is ‮unusual‬ weather. " + SENTENCE);
        assertTrue(text.startsWith("Extreme weather is unusual weather."), text);
        assertFalse(text.chars().anyMatch(c -> Character.getType(c) == Character.FORMAT));
    }

    @Test
    void keepsParagraphsAsBlankLines() {
        String text = ReadingText.extract("First paragraph is here. " + SENTENCE + "\n\n\nSecond one.\r\nThird one.");
        assertEquals("First paragraph is here. " + SENTENCE.strip() + "\n\nSecond one.\n\nThird\n\none.", text);
        assertFalse(text.contains("\r"));
    }

    @Test
    void cutsAtWholeSentencesUnderTheCap() {
        String text = ReadingText.extract(SENTENCE.repeat(30));
        assertTrue(text.length() <= ReadingText.MAX_EXTRACT);
        assertTrue(text.length() > ReadingText.MAX_EXTRACT - SENTENCE.length());
        assertTrue(text.endsWith("keep."));
    }

    @Test
    void stopsAtAParagraphThatDoesntFit() {
        String text = ReadingText.extract(SENTENCE.repeat(5) + "\n" + "x".repeat(800) + ".");
        assertEquals(SENTENCE.repeat(5).strip(), text);
    }

    @Test
    void tooLittleTextIsEmpty() {
        assertEquals("", ReadingText.extract("Python may refer to:"));
        assertEquals("", ReadingText.extract(null));
        // one huge first sentence can't be cut nicely, so it's not used
        assertEquals("", ReadingText.extract("a".repeat(900)));
    }

    @Test
    void htmlStaysPlainText() {
        // the frontend shows this as text, so it's harmless; we just don't change it
        String text = ReadingText.extract("<script>alert(1)</script> is how a page runs code. " + SENTENCE);
        assertTrue(text.startsWith("<script>alert(1)</script>"));
    }

    @Test
    void titlesAreOneCappedLine() {
        assertEquals("First aid", ReadingText.title(" First​ aid\n"));
        assertEquals("A B", ReadingText.title("A B"));
        assertEquals(ReadingText.MAX_TITLE, ReadingText.title("t".repeat(400)).length());
        assertEquals("", ReadingText.title(null));
    }

    @Test
    void titleCutNeverSplitsAnEmoji() {
        String title = ReadingText.title("t".repeat(ReadingText.MAX_TITLE - 1) + "😀");
        assertEquals(ReadingText.MAX_TITLE - 1, title.length());
    }

    @Test
    void proseKeepsSentencesAndDropsContentsListsAndNotesForEditors() {
        String opening = "This wikibook aims to be a high quality calculus textbook. Standard topics such as limits are covered. "
                + "Please contribute wherever you feel the need.\n\nIntroduction\nContributing\n"
                + "2.1  An Introduction to Limits\nA limit describes what a function approaches near a point.";
        assertEquals("Standard topics such as limits are covered.\nA limit describes what a function approaches near a point.",
                ReadingText.prose(opening));
        assertEquals("", ReadingText.prose(null));
        // hidden characters go here too
        assertEquals("Cells are the basic unit of life.", ReadingText.prose("Cells are the\u200B basic unit of life."));
    }

    @Test
    void pageTitlesReadLikeBookAndChapter() {
        assertEquals("Python Programming: Loops", ReadingText.pageTitle("Python Programming/Loops"));
        assertEquals("Causes of Wars: World War I and Total War",
                ReadingText.pageTitle("IB/Group 3/History/Route 2/Causes of Wars/World War I and Total War"));
        assertEquals("Calculus", ReadingText.pageTitle("Calculus"));
    }

    @Test
    void anAbstractsWrappedLinesBecomeOneParagraph() {
        assertEquals("We introduce spinors at a level for undergraduates.",
                ReadingText.oneParagraph("  We introduce spinors\n  at a level for\r\n undergraduates.\n"));
    }
}
