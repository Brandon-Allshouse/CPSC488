package edu.cpsc488.brainfeed.feed;

import org.junit.jupiter.api.Test;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

// The page reorder on its own, without a database. FeedOrderTest checks it on real feed pages.
class FeedVarietyTest {

    private static int counter;

    // A video from this channel and topic, with a fresh id.
    private static Video v(String channel, int topic) {
        counter++;
        return new Video("video%06d".formatted(counter).substring(0, 11), "Video " + counter, channel, topic,
                OffsetDateTime.parse("2026-01-15T10:00:00Z"));
    }

    private static void assertNoChannelTwiceInARow(Video before, List<Video> page) {
        List<Video> all = new ArrayList<>();
        if (before != null) {
            all.add(before);
        }
        all.addAll(page);
        for (int i = 1; i < all.size(); i++) {
            assertNotEquals(all.get(i - 1).channelTitle(), all.get(i).channelTitle(), "at " + i + ": " + all);
        }
    }

    @Test
    void spreadsOutAChannelThatCameInABunch() {
        List<Video> page = List.of(v("A", 1), v("A", 1), v("A", 1), v("B", 1), v("B", 1), v("C", 1), v("C", 1),
                v("D", 1), v("E", 1), v("F", 1));
        List<Video> arranged = FeedVariety.arrange(page, null);
        assertEquals(Set.copyOf(page), Set.copyOf(arranged));
        assertNoChannelTwiceInARow(null, arranged);
    }

    @Test
    void aChannelWithHalfThePageStillFits() {
        List<Video> page = List.of(v("A", 1), v("A", 1), v("A", 1), v("A", 1), v("A", 1), v("B", 1), v("C", 1),
                v("B", 1), v("C", 1), v("D", 1));
        assertNoChannelTwiceInARow(null, FeedVariety.arrange(page, null));
    }

    @Test
    void theLastVideoStaysLastAndTheFirstAvoidsThePreviousPage() {
        Video before = v("A", 1);
        List<Video> page = List.of(v("A", 1), v("B", 1), v("A", 1), v("C", 1), v("C", 1));
        List<Video> arranged = FeedVariety.arrange(page, before);
        assertSame(page.get(4), arranged.get(4));
        assertNoChannelTwiceInARow(before, arranged);
    }

    @Test
    void backsUpWhenTheEarliestChoiceWouldGetStuck() {
        // taking B then C (the earliest that fit) leaves A, A for the two slots before D: stuck
        Video before = v("X", 6);
        List<Video> page = List.of(v("B", 1), v("C", 2), v("A", 3), v("A", 4), v("D", 5));
        List<Video> arranged = FeedVariety.arrange(page, before);
        assertEquals(Set.copyOf(page), Set.copyOf(arranged));
        assertNoChannelTwiceInARow(before, arranged);
    }

    @Test
    void aChannelWithTooManyVideosIsStillSpreadOut() {
        // 7 of 10 from A can't all be kept apart, but they shouldn't come as one block either
        List<Video> page = List.of(v("A", 1), v("A", 1), v("A", 1), v("A", 1), v("A", 1), v("A", 1), v("A", 1),
                v("B", 1), v("C", 1), v("D", 1));
        List<Video> arranged = FeedVariety.arrange(page, null);
        assertEquals(Set.copyOf(page), Set.copyOf(arranged));
        int together = 0;
        for (int i = 1; i < arranged.size(); i++) {
            if (arranged.get(i - 1).channelTitle().equals(arranged.get(i).channelTitle())) {
                together++;
            }
        }
        // B and C can split the seven A's into three groups at most, so 4 pairs is the best there is
        // (as it came, all 6 pairs of A's were together)
        assertEquals(4, together, arranged.toString());
    }

    @Test
    void theEarliestVideoThatFitsGoesFirstSoTheShuffleMostlyStays() {
        List<Video> page = List.of(v("A", 1), v("B", 2), v("C", 1), v("D", 2));
        assertEquals(page, FeedVariety.arrange(page, null));
    }

    @Test
    void oneChannelOnlyIsLeftAsItIs() {
        List<Video> page = List.of(v("A", 1), v("A", 1), v("A", 1));
        assertEquals(page, FeedVariety.arrange(page, null));
    }

    @Test
    void breaksUpLongTopicRuns() {
        List<Video> page = List.of(v("A", 1), v("B", 1), v("C", 1), v("D", 1), v("E", 2), v("F", 2), v("G", 1));
        List<Video> arranged = FeedVariety.arrange(page, null);
        for (int i = 2; i < arranged.size(); i++) {
            int topic = arranged.get(i).topicId();
            assertEquals(false, arranged.get(i - 1).topicId() == topic && arranged.get(i - 2).topicId() == topic,
                    "three in a row at " + i + ": " + arranged);
        }
    }

    @Test
    void aPageOpensWithAnotherTopicThanThePreviousOneEnded() {
        Video before = v("Z", 1);
        List<Video> page = List.of(v("A", 1), v("B", 2), v("C", 1));
        assertEquals(2, FeedVariety.arrange(page, before).get(0).topicId());
    }

    @Test
    void emptyAndSingleVideoPagesAreUnchanged() {
        assertEquals(List.of(), FeedVariety.arrange(List.of(), null));
        List<Video> one = List.of(v("A", 1));
        assertEquals(one, FeedVariety.arrange(one, v("A", 1)));
    }
}
