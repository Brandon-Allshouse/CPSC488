package edu.cpsc488.brainfeed.study;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Turns a YouTube caption file (json3, as yt-dlp saves it) into plain text for the prompt, and
 * picks which part of a long one the model gets to read.
 *
 * <p>Captions are what the video's creator (or YouTube's speech recognition) says in the video,
 * so they're untrusted text like the description. This only tidies them; {@link StudyPrompt}
 * still runs them through {@code UntrustedText.forPrompt}.
 */
final class TranscriptCleaner {

    // About 5 hours of speech. A longer video only gets its first 5 hours spread out, which is
    // fine, and it keeps one huge caption file from using a lot of memory.
    static final int MAX_RAW_CHARS = 300_000;
    // Fewer words than this is a Short with music or a few on-screen words. The description
    // usually says more.
    static final int MIN_WORDS = 30;
    // How many evenly spaced pieces a long transcript is cut into, so questions can come from the
    // start, middle and end of a lesson instead of only its introduction.
    static final int PIECES = 6;
    static final String GAP = " ... ";
    // Rolling captions repeat at most one caption line (about 15 words), so this is plenty.
    static final int MAX_OVERLAP_WORDS = 50;

    private static final ObjectMapper MAPPER = new ObjectMapper();
    // [Music], [Applause], [Laughter], [ __ ] (YouTube's bleep)
    private static final Pattern SOUND_TAGS = Pattern.compile("\\[[^\\]]{0,40}\\]");
    private static final Pattern SOUND_WORDS = Pattern.compile(
            "(?i)\\((?:music|applause|laughs?|laughter|inaudible|silence|upbeat music|cheering)\\)");
    // >> marks a new speaker in auto captions; music notes wrap song lyrics
    private static final Pattern MARKS = Pattern.compile(">>|♪|♫|♬");
    private static final Pattern TIMESTAMPS = Pattern.compile("\\b\\d{1,2}:\\d{2}(:\\d{2})?([.,]\\d{1,3})?\\b");
    // TED and others start manual captions with the volunteers' names
    private static final Pattern CREDITS = Pattern.compile("(?is)^(transcriber|translator|reviewer):.*");
    private static final Pattern SPACES = Pattern.compile("\\s+");

    /** Static helpers only. */
    private TranscriptCleaner() {
    }

    /**
     * The spoken text of a json3 caption file: one line of plain text, without sound tags,
     * timestamps or repeats. Empty if the file isn't json3 or there's too little speech in it.
     */
    static Optional<String> fromJson3(String json) {
        JsonNode root;
        try {
            root = MAPPER.readTree(json == null ? "" : json);
        } catch (IOException e) {
            return Optional.empty();
        }
        if (root == null || !root.path("events").isArray()) {
            return Optional.empty();
        }
        List<String> lines = new ArrayList<>();
        int length = 0;
        for (JsonNode event : root.path("events")) {
            StringBuilder line = new StringBuilder();
            for (JsonNode seg : event.path("segs")) {
                line.append(seg.path("utf8").asText(""));
            }
            String cleaned = cleanLine(line.toString());
            if (cleaned.isEmpty()) {
                continue;
            }
            // +1 for the space each line is joined with
            length += addWithoutRepeats(lines, cleaned) + 1;
            if (length > MAX_RAW_CHARS) {
                break;
            }
        }
        String text = String.join(" ", lines);
        return isUsable(text) ? Optional.of(text) : Optional.empty();
    }

    /** One caption line without credits, sound tags, speaker marks, music notes or timestamps. */
    static String cleanLine(String line) {
        String cleaned = CREDITS.matcher(line.strip()).replaceAll("");
        cleaned = SOUND_TAGS.matcher(cleaned).replaceAll(" ");
        cleaned = SOUND_WORDS.matcher(cleaned).replaceAll(" ");
        cleaned = MARKS.matcher(cleaned).replaceAll(" ");
        cleaned = TIMESTAMPS.matcher(cleaned).replaceAll(" ");
        return SPACES.matcher(cleaned).replaceAll(" ").strip();
    }

    /**
     * Adds the line unless it repeats the one before. Some captions "roll": each line repeats the
     * end of the previous one, or the previous line again with a few words added. Returns how
     * many characters were added.
     */
    static int addWithoutRepeats(List<String> lines, String line) {
        if (lines.isEmpty()) {
            lines.add(line);
            return line.length();
        }
        String previous = lines.getLast();
        // a one-word line like "yes" can really be said twice, so only longer ones count
        if (line.equals(previous) || (line.contains(" ") && previous.endsWith(line))) {
            return 0;
        }
        if (line.startsWith(previous)) {
            lines.set(lines.size() - 1, line);
            return line.length() - previous.length();
        }
        String rest = withoutOverlap(previous, line);
        if (!rest.isEmpty()) {
            lines.add(rest);
        }
        return rest.length();
    }

    // "the cell makes energy" then "makes energy from glucose" becomes "from glucose". At least 2
    // words, so a line that happens to start with the same word ("the") is kept whole. At most
    // MAX_OVERLAP_WORDS: the check is quadratic, and an uploader's own caption file can put
    // thousands of words in one line, which would hold the study worker for hours.
    private static String withoutOverlap(String previous, String line) {
        String[] before = previous.split(" ");
        String[] after = line.split(" ");
        for (int words = Math.min(MAX_OVERLAP_WORDS, Math.min(before.length, after.length)); words >= 2; words--) {
            boolean same = true;
            for (int i = 0; i < words && same; i++) {
                same = before[before.length - words + i].equalsIgnoreCase(after[i]);
            }
            if (same) {
                return String.join(" ", List.of(after).subList(words, after.length));
            }
        }
        return line;
    }

    /** At least MIN_WORDS words. With fewer, the description is the better source. */
    static boolean isUsable(String text) {
        return text != null && !text.isBlank() && text.strip().split(" ").length >= MIN_WORDS;
    }

    /**
     * At most budget characters of the transcript. A short one is kept whole. A long one is cut
     * into {@link #PIECES} equal parts and the start of each is kept, joined with "...", so the
     * model sees the whole lesson instead of only the introduction. Pieces start and end on word
     * boundaries.
     */
    static String select(String text, int budget) {
        if (text.length() <= budget) {
            return text;
        }
        int pieceLength = (budget - GAP.length() * (PIECES - 1)) / PIECES;
        int partLength = text.length() / PIECES;
        List<String> pieces = new ArrayList<>();
        for (int i = 0; i < PIECES; i++) {
            int start = i == 0 ? 0 : wordStart(text, i * partLength);
            int end = wordEnd(text, start, Math.min(text.length(), start + pieceLength));
            if (end > start) {
                pieces.add(text.substring(start, end).strip());
            }
        }
        return String.join(GAP, pieces);
    }

    // the first character of the next word at or after index
    private static int wordStart(String text, int index) {
        int space = text.indexOf(' ', index);
        return space < 0 ? text.length() : space + 1;
    }

    // cuts back to the last space before end, unless the text ends there
    private static int wordEnd(String text, int start, int end) {
        if (end >= text.length()) {
            return text.length();
        }
        int space = text.lastIndexOf(' ', end);
        return space > start ? space : end;
    }
}
