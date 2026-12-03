package edu.cpsc488.brainfeed.study;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

// The fixtures in src/test/resources/transcripts are shaped like real yt-dlp json3 files.
class TranscriptCleanerTest {

    // A saved caption file from src/test/resources/transcripts.
    static String fixture(String name) throws IOException {
        try (InputStream in = TranscriptCleanerTest.class.getResourceAsStream("/transcripts/" + name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void autoCaptionsBecomeOnePlainLine() throws IOException {
        String text = TranscriptCleaner.fromJson3(fixture("auto-captions.json3")).orElseThrow();
        assertTrue(text.startsWith("hey econ students today we talk about economies of scale when a firm grows"));
        assertTrue(text.endsWith("constant returns to scale"));
        assertFalse(text.contains("\n"));
    }

    @Test
    void soundTagsAndSpeakerMarksAreRemoved() throws IOException {
        String text = TranscriptCleaner.fromJson3(fixture("auto-captions.json3")).orElseThrow();
        assertFalse(text.contains("[Music]"));
        assertFalse(text.contains("[Applause]"));
        assertFalse(text.contains(">>"));
        assertFalse(text.contains("  "));
    }

    @Test
    void manualCaptionsLoseTheTranslatorCreditsAndMusicNotes() throws IOException {
        String text = TranscriptCleaner.fromJson3(fixture("manual-captions.json3")).orElseThrow();
        assertTrue(text.startsWith("Have you ever wondered who has the authority to make laws"));
        assertFalse(text.contains("Translator"));
        assertFalse(text.contains("Reviewer"));
        assertFalse(text.contains("♪"));
        assertFalse(text.contains("(Music)"));
        assertTrue(text.contains("This is called federalism"));
    }

    @Test
    void rollingCaptionsAreNotRepeated() throws IOException {
        String text = TranscriptCleaner.fromJson3(fixture("rolling-captions.json3")).orElseThrow();
        assertTrue(text.startsWith("mitochondria make energy for the cell by breaking down glucose the process is"),
                text);
        assertEquals(1, text.split("breaking down glucose", -1).length - 1);
        assertEquals(1, text.split("mitochondria", -1).length - 1);
        // timestamps are gone too
        assertFalse(text.contains("00:05"));
    }

    @Test
    void aOneWordLineSaidAgainIsKept() {
        List<String> lines = new ArrayList<>(List.of("and it needs oxygen yes"));
        TranscriptCleaner.addWithoutRepeats(lines, "yes");
        assertEquals(List.of("and it needs oxygen yes", "yes"), lines);
    }

    @Test
    void anOverlapNeedsAtLeastTwoWords() {
        List<String> lines = new ArrayList<>(List.of("we start with the"));
        TranscriptCleaner.addWithoutRepeats(lines, "the cell wall");
        assertEquals(List.of("we start with the", "the cell wall"), lines);
    }

    @Test
    void aVideoThatIsOnlyMusicHasNoTranscript() throws IOException {
        assertTrue(TranscriptCleaner.fromJson3(fixture("music-only.json3")).isEmpty());
    }

    @Test
    void brokenFilesHaveNoTranscript() {
        assertTrue(TranscriptCleaner.fromJson3("not json").isEmpty());
        assertTrue(TranscriptCleaner.fromJson3("{\"events\": 5}").isEmpty());
        assertTrue(TranscriptCleaner.fromJson3("[]").isEmpty());
        assertTrue(TranscriptCleaner.fromJson3("").isEmpty());
        assertTrue(TranscriptCleaner.fromJson3(null).isEmpty());
    }

    @Test
    void aHugeCaptionFileIsOnlyReadUpToTheCap() {
        StringBuilder json = new StringBuilder("{\"events\": [");
        for (int i = 0; i < 40_000; i++) {
            json.append(i == 0 ? "" : ",").append("{\"segs\": [{\"utf8\": \"sentence number ").append(i).append("\"}]}");
        }
        String text = TranscriptCleaner.fromJson3(json.append("]}").toString()).orElseThrow();
        assertTrue(text.length() <= TranscriptCleaner.MAX_RAW_CHARS + 100);
    }

    @Test
    void twoHugeLinesThatNearlyMatchDontHangTheWorker() {
        // Before the overlap cap this took hours: every overlap length was compared word by word.
        String first = "a ".repeat(200_000) + "b";
        String second = "a ".repeat(200_000) + "c";
        List<String> lines = new ArrayList<>(List.of(first));
        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> TranscriptCleaner.addWithoutRepeats(lines, second));
        assertEquals(2, lines.size());
    }

    @Test
    void aShortTranscriptIsKeptWhole() {
        String text = "photosynthesis turns light into sugar";
        assertEquals(text, TranscriptCleaner.select(text, 4000));
    }

    @Test
    void aLongTranscriptIsSampledFromStartToEnd() {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < 3000; i++) {
            text.append("w").append(i).append(' ');
        }
        String selected = TranscriptCleaner.select(text.toString().strip(), 1000);
        assertTrue(selected.length() <= 1000, "length " + selected.length());
        String[] pieces = selected.split(" \\.\\.\\. ");
        assertEquals(TranscriptCleaner.PIECES, pieces.length);
        assertTrue(pieces[0].startsWith("w0 w1 w2"));
        // the last piece comes from the last sixth of the video
        int lastStart = Integer.parseInt(pieces[pieces.length - 1].split(" ")[0].substring(1));
        assertTrue(lastStart > 2400, "last piece starts at w" + lastStart);
        // every piece starts and ends on a whole word
        for (String piece : pieces) {
            for (String word : piece.split(" ")) {
                assertTrue(word.matches("w\\d+"), "cut word: " + word);
            }
        }
    }

    @Test
    void tooFewWordsIsNotUsable() {
        assertFalse(TranscriptCleaner.isUsable("only a few words here"));
        assertFalse(TranscriptCleaner.isUsable(" "));
        assertFalse(TranscriptCleaner.isUsable(null));
        assertTrue(TranscriptCleaner.isUsable("word ".repeat(TranscriptCleaner.MIN_WORDS)));
    }
}
