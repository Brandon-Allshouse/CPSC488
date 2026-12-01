package edu.cpsc488.brainfeed.reading;

import java.util.regex.Pattern;

/**
 * Cleans text from Wikipedia before we store it. Anyone can edit Wikipedia, so its text is
 * untrusted input: we keep plain text only, which the frontend shows as text (never as HTML), and
 * remove characters that could hide or reorder what's shown (zero-width and right-to-left marks).
 */
final class ReadingText {

    // The card shows a short read, not the whole article. Matches topic_readings in R__schema.sql.
    static final int MAX_EXTRACT = 700;
    static final int MAX_TITLE = 255;
    // Shorter than this is a stub with nothing to read, so the topic gets no card.
    static final int MIN_EXTRACT = 80;

    // Control characters except new lines, and format characters (zero-width spaces, bidi
    // overrides). Line and paragraph separators count as new lines.
    private static final Pattern INVISIBLE = Pattern.compile("[\\p{Cc}\\p{Cf}&&[^\\n]]");
    private static final Pattern LINE_BREAKS = Pattern.compile("[\\r\\u2028\\u2029\\u0085]");
    // Plain-text extracts lose the pronunciation templates but keep their brackets, leaving
    // "Linux ( LIN-uuks) is..." or "Calculus (; ) is...". Real brackets don't start with a space.
    private static final Pattern PRONUNCIATION = Pattern.compile("\\s*\\((?:\\s[^()]*|[\\s;,]*)\\)");
    private static final Pattern SPACES = Pattern.compile("[\\p{Zs}\\t]+");
    // a sentence ends with . ! or ? followed by a space, or at the end of the paragraph
    private static final Pattern SENTENCE_END = Pattern.compile("(?<=[.!?])\\s+");

    /** Static helpers only. */
    private ReadingText() {
    }

    /** A page title on one line, capped. */
    static String title(String text) {
        if (text == null) {
            return "";
        }
        String clean = SPACES.matcher(INVISIBLE.matcher(LINE_BREAKS.matcher(text).replaceAll(" ")).replaceAll(""))
                .replaceAll(" ").replace("\n", " ").strip();
        return cut(clean, MAX_TITLE);
    }

    /**
     * The opening paragraphs, whole sentences only, up to {@link #MAX_EXTRACT} characters.
     * Paragraphs are separated by a blank line. Empty if there's too little to be worth reading.
     */
    static String extract(String text) {
        if (text == null) {
            return "";
        }
        String clean = LINE_BREAKS.matcher(text).replaceAll("\n");
        clean = INVISIBLE.matcher(clean).replaceAll("");
        clean = PRONUNCIATION.matcher(clean).replaceAll("");
        StringBuilder out = new StringBuilder();
        paragraphs:
        for (String paragraph : clean.split("\n+")) {
            String line = SPACES.matcher(paragraph).replaceAll(" ").strip();
            if (line.isEmpty()) {
                continue;
            }
            String before = out.isEmpty() ? "" : "\n\n";
            for (String sentence : SENTENCE_END.split(line)) {
                String piece = before + sentence;
                if (out.length() + piece.length() > MAX_EXTRACT) {
                    break paragraphs;
                }
                out.append(piece);
                before = " ";
            }
        }
        return out.length() < MIN_EXTRACT ? "" : out.toString();
    }

    // Never cuts an emoji in half.
    private static String cut(String s, int maxLength) {
        if (s.length() <= maxLength) {
            return s;
        }
        int end = Character.isHighSurrogate(s.charAt(maxLength - 1)) ? maxLength - 1 : maxLength;
        return s.substring(0, end);
    }
}
