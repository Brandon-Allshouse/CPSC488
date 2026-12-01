package edu.cpsc488.brainfeed.feed;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Whose thumbs shape a feed page. A signed-in user's votes are read from the database by user id;
 * a guest's votes live in their browser and arrive as the {@code disliked} and {@code liked} query
 * parameters. Never both: a signed-in user's query parameters are ignored, so nobody can make the
 * server read somebody else's votes, and a guest can only change what their own response looks like.
 *
 * @param userId       the signed-in user, or null for a guest
 * @param guestDisliked a guest's disliked video ids (already checked to look like YouTube ids)
 * @param guestLiked    a guest's liked video ids, never overlapping {@code guestDisliked}
 */
public record FeedVotes(Long userId, Set<String> guestDisliked, Set<String> guestLiked) {

    /** No votes at all: the plain shuffled feed. */
    public static final FeedVotes NONE = new FeedVotes(null, Set.of(), Set.of());

    /** Copies the sets so they can't change later, and drops liked ids that are also disliked. */
    public FeedVotes {
        guestDisliked = Set.copyOf(guestDisliked);
        // A video can't be both. If a tampered browser sends one in both lists, dislike wins, since
        // hiding a video is the safer outcome.
        Set<String> liked = new LinkedHashSet<>(guestLiked);
        liked.removeAll(guestDisliked);
        guestLiked = Set.copyOf(liked);
    }

    /** A signed-in user's votes, read from the database by id. */
    public static FeedVotes ofUser(long userId) {
        return new FeedVotes(userId, Set.of(), Set.of());
    }

    /** A guest's votes, from the feed request's query parameters (already checked). */
    public static FeedVotes ofGuest(Set<String> disliked, Set<String> liked) {
        return new FeedVotes(null, disliked, liked);
    }
}
