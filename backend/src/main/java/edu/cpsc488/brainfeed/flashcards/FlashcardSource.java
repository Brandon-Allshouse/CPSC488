package edu.cpsc488.brainfeed.flashcards;

import java.util.Objects;

/**
 * What a set of flashcards is written from: one video, or one Quick read (one row of
 * topic_readings, which holds a reading per topic and source). Each source gets one shared set
 * (flashcard_sets), like a video's summary and quiz.
 *
 * @param youtubeId the video, or null for a reading
 * @param readingId the reading's id (topic_readings.id), or null for a video
 */
public record FlashcardSource(String youtubeId, Long readingId) {

    /** One or the other, never both. */
    public FlashcardSource {
        if ((youtubeId == null) == (readingId == null)) {
            throw new IllegalArgumentException("A flashcard source is a video or a reading");
        }
    }

    /** A video's set. */
    public static FlashcardSource video(String youtubeId) {
        return new FlashcardSource(Objects.requireNonNull(youtubeId), null);
    }

    /** A Quick read's set, by its reading id. */
    public static FlashcardSource reading(long readingId) {
        return new FlashcardSource(null, readingId);
    }

    /** True for a video, false for a reading. */
    public boolean isVideo() {
        return youtubeId != null;
    }

    /** One string per source, for the generator's queue and logs ("video:abc", "reading:12"). */
    String key() {
        return isVideo() ? "video:" + youtubeId : "reading:" + readingId;
    }
}
