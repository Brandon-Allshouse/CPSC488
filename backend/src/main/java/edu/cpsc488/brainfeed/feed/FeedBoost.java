package edu.cpsc488.brainfeed.feed;

/**
 * A topic whose videos a signed-in viewer's feed brings forward a little, worked out from their
 * topic mastery (mastery/FeedBoosts; "Mastery in the feed" in docs/api.md). The feed never brings
 * forward more than about one video in {@link VideoRepository#BOOST_EVERY}.
 *
 * @param label          what a brought-forward card says, like "Practice: Algebra 2" or "Toward level 3"
 * @param unansweredOnly only the topic's videos the viewer hasn't answered a quiz question of
 *                       count: the checkpoint is waiting for answers in more videos
 * @param weight         1, or 2 to come up sooner than the other brought-forward videos
 */
public record FeedBoost(int topicId, String label, boolean unansweredOnly, int weight) {
}
