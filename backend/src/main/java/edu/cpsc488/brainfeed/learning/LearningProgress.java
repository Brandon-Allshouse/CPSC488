package edu.cpsc488.brainfeed.learning;

import java.time.OffsetDateTime;

/** A Study notebook video and where the user says they are with it. */
public record LearningProgress(String youtubeId, String title, String creator, String status,
                               OffsetDateTime completedAt, OffsetDateTime reviewedAt,
                               OffsetDateTime updatedAt) {
}
