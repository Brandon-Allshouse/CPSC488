package edu.cpsc488.brainfeed.study;

/**
 * The same video text the summary prompt uses, for other features that write from a video
 * (flashcards/). The cleaners stay package-private here; this only hands out their results, so
 * every prompt built from a video reads the same cleaned, sampled text.
 */
public final class VideoSourceText {

    /** Static helpers only. */
    private VideoSourceText() {
    }

    /**
     * A transcript sampled down to {@code budget} characters in evenly spaced pieces (see
     * TranscriptCleaner.select). Still untrusted: the caller cleans it for the prompt.
     */
    public static String transcript(String transcript, int budget) {
        return TranscriptCleaner.select(transcript, budget);
    }

    /**
     * A description with links, hashtags, promotion and repeats removed and its most relevant
     * sentences kept, up to {@code budget} characters (see DescriptionCleaner.clean). Still untrusted.
     */
    public static String description(String description, String title, String topic, int budget) {
        return DescriptionCleaner.clean(description, title, topic, budget);
    }
}
