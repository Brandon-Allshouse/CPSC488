package edu.cpsc488.brainfeed.feed;

import java.time.OffsetDateTime;

/**
 * A YouTube video in the feed. {@code title} and {@code channelTitle} come from YouTube, so they're
 * untrusted: the frontend shows them as plain text only. {@code durationSeconds} is null when we
 * don't know the length yet (videos saved before lengths were looked up, or a failed lookup).
 */
public record Video(String youtubeId, String title, String channelTitle, int topicId, OffsetDateTime publishedAt,
                    Integer durationSeconds) {

    /** A video whose length we don't know. */
    public Video(String youtubeId, String title, String channelTitle, int topicId, OffsetDateTime publishedAt) {
        this(youtubeId, title, channelTitle, topicId, publishedAt, null);
    }

    /** The same video with its length filled in (null if unknown). */
    public Video withDuration(Integer seconds) {
        return new Video(youtubeId, title, channelTitle, topicId, publishedAt, seconds);
    }
}
