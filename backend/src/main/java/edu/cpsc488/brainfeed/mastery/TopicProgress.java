package edu.cpsc488.brainfeed.mastery;

import java.time.Instant;

/**
 * Where one user is in one topic: the level, progress toward the next checkpoint and whether it can
 * be taken now. Worked out from a {@link Row} (what the database knows) by {@link #of}, which holds
 * all the unlock rules so they're tested without a database.
 *
 * @param subjectId     the top-level subject the topic sits under (itself for a subject)
 * @param parent        the topic's parent when that isn't the subject (a third-level topic like
 *                      CISSP under Security Certifications), else null
 * @param nextLevel     the level the next checkpoint leads to, or null at the top level
 * @param rightAnswers  right first answers since reaching this level
 * @param videos        different videos with a right answer, all time
 * @param status        {@link Status} in lowercase
 * @param hint          one plain sentence on what to do next (shown under the topic)
 * @param retryAt       when a failed checkpoint can be tried again, while the wait lasts
 * @param lastPracticed the last right answer or checkpoint pass in the topic
 */
public record TopicProgress(int topicId, String topic, int subjectId, String subject, String parent, int level,
                            Integer nextLevel, int rightAnswers, int rightNeeded, int videos, int videosNeeded,
                            String status, String hint, Instant retryAt, boolean needsPractice,
                            Instant lastPracticed) {

    /** What the next checkpoint is waiting for. */
    enum Status {
        /** Unlocked and can be started. */
        READY,
        /** This topic's checkpoint is open right now. */
        OPEN,
        /** Not enough right answers or videos yet. */
        LOCKED,
        /** Unlocked, but fewer than 5 questions from 2 videos to draw from. */
        NEEDS_VIDEOS,
        /** A checkpoint failed less than an hour ago. */
        COOLDOWN,
        /** Level 5: nothing left to unlock. */
        TOP
    }

    /**
     * What the database says about one topic for one user. {@code storedLevel} and the dates after
     * it are null without a {@code topic_mastery} row (level 1 from answers alone).
     *
     * @param rightSince    right first answers since the stored level was reached (or since the first one)
     * @param quizVideos    the topic's videos with a quiz that the user has answered at least once
     * @param quizQuestions how many questions those quizzes hold together
     */
    record Row(int topicId, String topic, Integer parentId, String parentName, Integer grandId, String grandName,
               Instant firstRightAt, Instant lastRightAt, int videosRight, Integer storedLevel,
               Instant levelReachedAt, Instant lastFailedAt, int quizVideos, int quizQuestions, int rightSince) {
    }

    /** The progress for one row. {@code openTopicId} is the topic of the user's open checkpoint, if any. */
    static TopicProgress of(Row row, Integer openTopicId, Instant now) {
        int level = row.storedLevel() != null ? row.storedLevel() : 1;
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

        // A pass counts as practice too, so passing a checkpoint clears "needs practice".
        Instant lastPracticed = latest(row.lastRightAt(), level > 1 ? row.levelReachedAt() : null);
        boolean needsPractice = MasteryRules.needsPractice(lastPracticed, now);

        if (level >= MasteryRules.MAX_LEVEL) {
            return new TopicProgress(row.topicId(), row.topic(), subjectId, subject, parent, level, null,
                    row.rightSince(), 0, row.videosRight(), 0, name(Status.TOP),
                    "You've reached the top level.", null, needsPractice, lastPracticed);
        }
        int rightNeeded = MasteryRules.rightNeeded(level);
        int videosNeeded = MasteryRules.videosNeeded(level);
        int next = level + 1;
        Instant retryAt = row.lastFailedAt() == null ? null : row.lastFailedAt().plus(MasteryRules.COOLDOWN);
        boolean coolingDown = retryAt != null && retryAt.isAfter(now);

        Status status;
        String hint;
        if (openTopicId != null && openTopicId == row.topicId()) {
            status = Status.OPEN;
            hint = "Your level " + next + " checkpoint is open. Pick up where you left off.";
        } else if (row.rightSince() < rightNeeded || row.videosRight() < videosNeeded) {
            status = Status.LOCKED;
            hint = lockedHint(row.rightSince(), rightNeeded, row.videosRight(), videosNeeded, next);
        } else if (coolingDown) {
            status = Status.COOLDOWN;
            hint = "You can try the level " + next + " checkpoint again in "
                    + MasteryRules.minutes(MasteryRules.minutesLeft(retryAt, now)) + ".";
        } else if (row.quizQuestions() < MasteryRules.CHECKPOINT_QUESTIONS
                || row.quizVideos() < MasteryRules.MIN_CHECKPOINT_VIDEOS) {
            status = Status.NEEDS_VIDEOS;
            hint = needsVideosHint(row.topic());
        } else {
            status = Status.READY;
            hint = "Your level " + next + " checkpoint is ready: 5 questions from videos you've watched. "
                    + "Get 4 right to pass.";
        }
        return new TopicProgress(row.topicId(), row.topic(), subjectId, subject, parent, level, next,
                row.rightSince(), rightNeeded, row.videosRight(), videosNeeded, name(status), hint,
                coolingDown ? retryAt : null, needsPractice, lastPracticed);
    }

    /** True when the checkpoint can be started now. */
    boolean ready() {
        return name(Status.READY).equals(status);
    }

    /** "Watch one more video in Algebra 2 and answer its quiz..." Also the 409 when a start finds too few questions. */
    static String needsVideosHint(String topic) {
        return "Watch one more video in " + topic + " and answer its quiz to unlock this checkpoint.";
    }

    // "Get 2 more right answers to unlock the level 3 checkpoint." The counts are shown next to it,
    // so this only says what's missing.
    private static String lockedHint(int right, int rightNeeded, int videos, int videosNeeded, int next) {
        int moreRight = Math.max(0, rightNeeded - right);
        int moreVideos = Math.max(0, videosNeeded - videos);
        String answers = moreRight == 1 ? "1 more right answer" : moreRight + " more right answers";
        String inVideos = moreVideos == 1 ? "a right answer in 1 more video" : "right answers in " + moreVideos + " more videos";
        // A right answer in a new video counts toward both, so when more videos are missing than
        // answers, the videos are all there is to say.
        String what;
        if (moreVideos >= moreRight) {
            what = inVideos;
        } else if (moreVideos > 0) {
            what = answers + ", including " + inVideos;
        } else {
            what = answers;
        }
        return "Get " + what + " to unlock the level " + next + " checkpoint.";
    }

    private static String name(Status status) {
        return status.name().toLowerCase(java.util.Locale.ROOT);
    }

    private static Instant latest(Instant a, Instant b) {
        if (a == null) {
            return b;
        }
        return b == null || a.isAfter(b) ? a : b;
    }
}
