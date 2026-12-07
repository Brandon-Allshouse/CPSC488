package edu.cpsc488.brainfeed.mastery;

import java.time.Instant;
import java.util.Locale;

/**
 * A placement ("Already know a topic?") the user could take: a followed topic where they're at
 * level 0 or 1, and whether it can be taken now. Worked out from a {@link Row} by {@link #of}, which
 * holds the rules so they're tested without a database.
 *
 * @param subjectId the top-level subject the topic sits under (itself for a subject)
 * @param parent    the topic's parent when that isn't the subject, else null
 * @param level     0 (no level yet) or 1
 * @param status    {@link Status} in lowercase
 * @param hint      one plain sentence on what happens next
 * @param retryAt   when the next placement in this topic can start, while the day's wait lasts
 * @param videos    the topic's videos with a quiz, of which {@code videosNeeded} are needed
 */
public record Placement(int topicId, String topic, int subjectId, String subject, String parent, int level,
                        String status, String hint, Instant retryAt, int videos, int videosNeeded) {

    /** Whether the placement can be taken now. */
    enum Status {
        /** Can be started. */
        READY,
        /** This topic's placement is open right now. */
        OPEN,
        /** Fewer than 5 quiz questions from 3 videos in the topic to draw from. */
        NEEDS_VIDEOS,
        /** A placement in this topic started less than a day ago. */
        WAIT
    }

    /**
     * What the database says about one followed topic.
     *
     * @param level          the user's level there now (0 without one)
     * @param quizVideos     the topic's videos with a quiz, anyone's
     * @param quizQuestions  how many questions those quizzes hold together
     * @param lastStartedAt  when the user last started a placement here, or null
     */
    record Row(int topicId, String topic, Integer parentId, String parentName, Integer grandId, String grandName,
               int level, int quizVideos, int quizQuestions, Instant lastStartedAt) {
    }

    /** The placement for one row. {@code openTopicId} is the topic of the user's open placement, if any. */
    static Placement of(Row row, Integer openTopicId, Instant now) {
        int subjectId;
        String subject;
        String parent = null;
        if (row.grandId() != null) {
            subjectId = row.grandId();
            subject = row.grandName();
            parent = row.parentName();
        } else if (row.parentId() != null) {
            subjectId = row.parentId();
            subject = row.parentName();
        } else {
            subjectId = row.topicId();
            subject = row.topic();
        }
        Instant retryAt = row.lastStartedAt() == null ? null : row.lastStartedAt().plus(MasteryRules.PLACEMENT_EVERY);

        Status status;
        String hint;
        if (openTopicId != null && openTopicId == row.topicId()) {
            status = Status.OPEN;
            hint = "Your " + row.topic() + " placement is open. Pick up where you left off.";
        } else if (retryAt != null && retryAt.isAfter(now)) {
            status = Status.WAIT;
            hint = "You can take another " + row.topic() + " placement in " + timeLeft(retryAt, now) + ".";
        } else if (row.quizVideos() < MasteryRules.MIN_PLACEMENT_VIDEOS
                || row.quizQuestions() < MasteryRules.CHECKPOINT_QUESTIONS) {
            status = Status.NEEDS_VIDEOS;
            hint = needsVideosHint(row.topic(), row.quizVideos());
        } else {
            status = Status.READY;
            hint = "Answer 5 questions from videos in " + row.topic() + ". Get 4 right to go straight to level "
                    + MasteryRules.PLACEMENT_LEVEL + ".";
        }
        return new Placement(row.topicId(), row.topic(), subjectId, subject, parent, row.level(),
                status.name().toLowerCase(Locale.ROOT), hint, status == Status.WAIT ? retryAt : null,
                row.quizVideos(), MasteryRules.MIN_PLACEMENT_VIDEOS);
    }

    /** True when the placement can be started now. */
    boolean ready() {
        return Status.READY.name().toLowerCase(Locale.ROOT).equals(status);
    }

    /**
     * "A placement needs quizzes from 3 videos in Algebra 2, and it has 1 so far..." Quizzes are
     * written as videos come up in feeds, so the topic fills in by itself. Also the 409 when a start
     * finds too few questions.
     */
    static String needsVideosHint(String topic, int quizVideos) {
        String more = " More are written as its videos come up in the feed.";
        if (quizVideos >= MasteryRules.MIN_PLACEMENT_VIDEOS) {
            return "A placement needs 5 quiz questions from videos in " + topic + ", and there aren't that many yet." + more;
        }
        String have;
        if (quizVideos == 0) {
            have = "none of its videos has one yet";
        } else if (quizVideos == 1) {
            have = "only 1 video has one so far";
        } else {
            have = "only " + quizVideos + " videos have one so far";
        }
        return "A placement needs quizzes from " + MasteryRules.MIN_PLACEMENT_VIDEOS + " videos in " + topic + ", and "
                + have + "." + more;
    }

    // "5 hours", "1 hour" or, in the last hour, "12 minutes".
    static String timeLeft(Instant until, Instant now) {
        long minutes = MasteryRules.minutesLeft(until, now);
        if (minutes < 60) {
            return MasteryRules.minutes(minutes);
        }
        long hours = (minutes + 59) / 60;
        return hours == 1 ? "1 hour" : hours + " hours";
    }
}
