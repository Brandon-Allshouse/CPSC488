package edu.cpsc488.brainfeed.feed;

import java.time.OffsetDateTime;

/**
 * A YouTube video in the feed. {@code title} and {@code channelTitle} come from YouTube, so they're
 * untrusted: the frontend shows them as plain text only. {@code durationSeconds} is null when we
 * don't know the length yet (videos saved before lengths were looked up, or a failed lookup).
 * {@code boost} says why a signed-in viewer's feed brought the video forward ("Practice: Algebra 2",
 * "Toward level 3", see {@link FeedBoost}); null for everything else. It can hold a topic name a
 * user typed, so it's plain text too.
 */
public record Video(String youtubeId, String title, String channelTitle, int topicId, OffsetDateTime publishedAt,
                    Integer durationSeconds, String boost) {

    /** A video whose length we don't know. */
    public Video(String youtubeId, String title, String channelTitle, int topicId, OffsetDateTime publishedAt) {
        this(youtubeId, title, channelTitle, topicId, publishedAt, null, null);
    }

    /** A video that wasn't brought forward. */
    public Video(String youtubeId, String title, String channelTitle, int topicId, OffsetDateTime publishedAt,
                 Integer durationSeconds) {
        this(youtubeId, title, channelTitle, topicId, publishedAt, durationSeconds, null);
    }

    /** The same video with its length filled in (null if unknown). */
    public Video withDuration(Integer seconds) {
        return new Video(youtubeId, title, channelTitle, topicId, publishedAt, seconds, boost);
    }

    /** The same video, marked as brought forward with this reason. */
    public Video withBoost(String reason) {
        return new Video(youtubeId, title, channelTitle, topicId, publishedAt, durationSeconds, reason);
    }
}
