package edu.cpsc488.brainfeed.mastery;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * The rules for topic levels and checkpoints ("Topic mastery API" in docs/api.md), kept apart from
 * the SQL so they can be tested on their own. The CHECKs in R__schema.sql repeat the numbers.
 *
 * <ul>
 *   <li>Level 1 comes with the first right first answer in a topic; 5 is the top.</li>
 *   <li>From level L, the checkpoint for L+1 unlocks after 3*L right first answers in the topic
 *       since level L was reached, with right answers in at least L+1 different videos (all time).</li>
 *   <li>A checkpoint is 5 questions from the topic's videos the user has already answered; at most
 *       one wrong passes. A fail means a 1 hour wait before the next try in that topic.</li>
 *   <li>Nothing right and no pass in a topic for 21 days shows "needs practice". Levels are kept.</li>
 *   <li>A placement is a test-out for a followed topic at level 0 or 1: 5 questions from any of the
 *       topic's quizzes, spread over at least 3 videos. A pass goes straight to level 2, never higher.
 *       One a day per topic, passed or not.</li>
 * </ul>
 */
public final class MasteryRules {

    public static final int MAX_LEVEL = 5;
    static final int RIGHT_ANSWERS_PER_LEVEL = 3;
    public static final int CHECKPOINT_QUESTIONS = 5;
    // Pass with at most this many wrong, so 4 of 5. When a question is dropped (its quiz was
    // rewritten or the video banned mid-checkpoint) the same rule grades what's left.
    static final int MAX_WRONG_TO_PASS = 1;
    static final int MIN_CHECKPOINT_VIDEOS = 2;
    static final Duration COOLDOWN = Duration.ofHours(1);
    static final Duration CHECKPOINT_TIME = Duration.ofMinutes(30);
    static final Duration PRACTICE_AFTER = Duration.ofDays(21);
    // Ten tries a day is far more than anyone needs (a pass takes a few minutes and a fail an hour's
    // wait); it stops a script from cycling checkpoints to see every stored question.
    static final int STARTS_PER_DAY = 10;

    /** Where a passed placement puts you: never higher, so the later levels are still earned. */
    public static final int PLACEMENT_LEVEL = 2;
    /** Placements are offered up to this level; from level 2 on there's nothing to skip. */
    static final int PLACEMENT_MAX_FROM_LEVEL = 1;
    // A placement draws from quizzes the user may never have seen, so it's spread wider than a level
    // checkpoint: knowing one video's quiz can't carry it.
    static final int MIN_PLACEMENT_VIDEOS = 3;
    // One a day per topic, passed or failed: the right answers show after each question, so a quick
    // retake would mostly test memory of the last one.
    static final Duration PLACEMENT_EVERY = Duration.ofDays(1);

    private MasteryRules() {
    }

    /** Right first answers needed at {@code level} (since reaching it) to unlock the next checkpoint. */
    static int rightNeeded(int level) {
        return RIGHT_ANSWERS_PER_LEVEL * level;
    }

    /** Different videos with a right answer (all time) needed at {@code level} to unlock the next checkpoint. */
    static int videosNeeded(int level) {
        return level + 1;
    }

    /** Whether a finished checkpoint passed: something was left to grade and at most one was wrong. */
    static boolean passed(int graded, int wrong) {
        return graded > 0 && wrong <= MAX_WRONG_TO_PASS;
    }

    /** True when the last right answer or pass in a topic was more than 21 days ago. */
    static boolean needsPractice(Instant lastPracticed, Instant now) {
        return lastPracticed != null && lastPracticed.plus(PRACTICE_AFTER).isBefore(now);
    }

    /** Whole minutes left until {@code until}, at least 1, for "try again in 12 minutes". */
    static long minutesLeft(Instant until, Instant now) {
        long seconds = Duration.between(now, until).toSeconds();
        return Math.max(1, (seconds + 59) / 60);
    }

    /** "1 minute" or "12 minutes". */
    static String minutes(long count) {
        return count == 1 ? "1 minute" : count + " minutes";
    }

    /**
     * A question that could go in a checkpoint.
     *
     * @param priority     0 missed and not cleared, 1 answered before, 2 not answered yet
     * @param answeredAt   when the user's first answer was given; null when not answered
     */
    record Candidate(String youtubeId, int questionIndex, int priority, Instant answeredAt) {
    }

    /** What goes in a checkpoint, in order. */
    record Pick(String youtubeId, int questionIndex) {
    }

    // Missed first, then the ones answered longest ago, then not answered yet. Ties are broken by
    // video and question number, so the same data always gives the same checkpoint.
    private static final Comparator<Candidate> ORDER = Comparator
            .comparingInt(Candidate::priority)
            .thenComparing(Candidate::answeredAt, Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparing(Candidate::youtubeId)
            .thenComparingInt(Candidate::questionIndex);

    /**
     * Picks the checkpoint's questions, spread across videos: in round r a video can have at most r
     * questions, so with two or more videos the first round already takes one from each before any
     * video gets a second. Within a round the order above decides. Empty when there aren't
     * {@link #CHECKPOINT_QUESTIONS} questions from at least {@link #MIN_CHECKPOINT_VIDEOS} videos.
     */
    static List<Pick> pick(List<Candidate> candidates) {
        return spread(candidates.stream().distinct().sorted(ORDER).toList(), MIN_CHECKPOINT_VIDEOS);
    }

    /**
     * Picks a placement's questions: ones the user hasn't seen first (priority 0 before 1), in a
     * random order within that, spread like {@link #pick} but over at least
     * {@link #MIN_PLACEMENT_VIDEOS} videos. Random so a retake the next day doesn't simply repeat
     * the last one; the user can't choose the questions either way. Empty when there aren't enough.
     */
    static List<Pick> pickPlacement(List<Candidate> candidates, Random random) {
        List<Candidate> shuffled = new ArrayList<>(new LinkedHashSet<>(candidates));
        Collections.shuffle(shuffled, random);
        // List.sort is stable, so the shuffle stays the order within each priority.
        shuffled.sort(Comparator.comparingInt(Candidate::priority));
        return spread(shuffled, MIN_PLACEMENT_VIDEOS);
    }

    // Takes questions in the given order, in rounds, so no video gets a second before each has one.
    private static List<Pick> spread(List<Candidate> sorted, int minVideos) {
        Set<String> videos = new HashSet<>();
        sorted.forEach(c -> videos.add(c.youtubeId()));
        if (sorted.size() < CHECKPOINT_QUESTIONS || videos.size() < minVideos) {
            return List.of();
        }
        List<Pick> picked = new ArrayList<>();
        Set<Candidate> taken = new HashSet<>();
        Map<String, Integer> perVideo = new HashMap<>();
        for (int round = 1; picked.size() < CHECKPOINT_QUESTIONS; round++) {
            for (Candidate candidate : sorted) {
                if (picked.size() == CHECKPOINT_QUESTIONS) {
                    break;
                }
                int already = perVideo.getOrDefault(candidate.youtubeId(), 0);
                if (already < round && taken.add(candidate)) {
                    perVideo.put(candidate.youtubeId(), already + 1);
                    picked.add(new Pick(candidate.youtubeId(), candidate.questionIndex()));
                }
            }
        }
        return List.copyOf(picked);
    }
}
