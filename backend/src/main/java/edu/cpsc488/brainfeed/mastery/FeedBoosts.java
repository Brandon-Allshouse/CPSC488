package edu.cpsc488.brainfeed.mastery;

import edu.cpsc488.brainfeed.feed.FeedBoost;

import java.util.Optional;

/**
 * Which of a signed-in user's topics their feed brings forward a little ("Mastery in the feed" in
 * docs/api.md). Kept apart from the SQL like {@link MasteryRules}, so it's tested on its own; how
 * far forward and how often is VideoRepository's part.
 *
 * <ul>
 *   <li><b>Needs practice</b> (quiet for 21 days): any of its videos, "Practice: Algebra 2".</li>
 *   <li><b>Waiting only on more videos</b>: the right answers are there but the checkpoint needs
 *       answers in more videos, or it's unlocked but has too few questions to draw from. Videos the
 *       user hasn't answered yet, preferred over the rest, "Toward level 3".</li>
 *   <li><b>At least halfway</b> to the next checkpoint's right answers: any of its videos,
 *       "Toward level 3".</li>
 * </ul>
 * A checkpoint that's ready (or open, or at the top level) brings nothing forward: there's nothing
 * more to watch for it.
 */
final class FeedBoosts {

    /** How much sooner "unanswered videos" boosts come up than the others, among boosted videos. */
    static final int NEW_VIDEOS_WEIGHT = 2;

    private FeedBoosts() {
    }

    /** The boost for one topic, if it gets one. */
    static Optional<FeedBoost> of(TopicProgress topic) {
        if (topic.needsPractice()) {
            return Optional.of(new FeedBoost(topic.topicId(), "Practice: " + topic.topic(), false, 1));
        }
        if (topic.nextLevel() == null) {
            return Optional.empty();
        }
        String toward = "Toward level " + topic.nextLevel();
        boolean enoughRight = topic.rightAnswers() >= topic.rightNeeded();
        boolean lockedOnVideos = "locked".equals(topic.status()) && enoughRight && topic.videos() < topic.videosNeeded();
        if ("needs_videos".equals(topic.status()) || lockedOnVideos) {
            return Optional.of(new FeedBoost(topic.topicId(), toward, true, NEW_VIDEOS_WEIGHT));
        }
        if ("locked".equals(topic.status()) && 2 * topic.rightAnswers() >= topic.rightNeeded()) {
            return Optional.of(new FeedBoost(topic.topicId(), toward, false, 1));
        }
        return Optional.empty();
    }
}
