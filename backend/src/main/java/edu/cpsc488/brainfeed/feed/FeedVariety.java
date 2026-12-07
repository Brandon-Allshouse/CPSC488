package edu.cpsc488.brainfeed.feed;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Reorders one feed page so it doesn't play two videos from the same channel back to back, or
 * more than {@link #MAX_TOPIC_RUN} from the same topic in a row, when the page has a way around it
 * ("Variety" in docs/api.md).
 *
 * <p>Only the order inside the page changes, never which videos are on it, so paging stays exactly
 * as stable as the query behind it. To also hold across the page boundary, the last video stays
 * last: then the card just before page n is always the video at offset - 1 in the query's order,
 * which the controller fetches along with the page and passes in as {@code before}. No page has to
 * know how the one before it was arranged.
 *
 * <p>Each slot takes the earliest video in the query's order that breaks no rule and still leaves
 * a way to place the rest, so the shuffle mostly stays as it was. A plain greedy pass got stuck
 * on real pages (the last few videos all from one channel), hence the search, which backs up when
 * it gets stuck. It's capped at {@link #MAX_STEPS} steps; past that, or when no order keeps every
 * rule, the topic rule is loosened first (runs of three, then any length, still keeping runs short
 * where it can), and if one channel simply has too many videos on the page
 * they're spread out as well as they go ({@link #spreadOut}). A page is at most 10 videos, so this
 * is a fixed, small amount of work per page.
 */
final class FeedVariety {

    /** At most this many videos from the same topic in a row. */
    static final int MAX_TOPIC_RUN = 2;

    /** How many placements one search may try before giving up on that set of rules. */
    static final int MAX_STEPS = 5_000;

    private FeedVariety() {
    }

    /**
     * The page in its new order.
     *
     * @param page   the page in the query's order
     * @param before the video shown just before this page (the query's video at offset - 1), or null on page 0
     */
    static List<Video> arrange(List<Video> page, Video before) {
        if (page.size() < 2) {
            return page;
        }
        for (int topicLimit : new int[] {MAX_TOPIC_RUN, MAX_TOPIC_RUN + 1, Integer.MAX_VALUE}) {
            List<Video> arranged = new Search(page, before, topicLimit).run();
            if (arranged != null) {
                return arranged;
            }
        }
        return spreadOut(page, before);
    }

    /**
     * For a page with no order that keeps every channel apart (6 of 10 from one channel, say):
     * each slot takes the earliest video from another channel than the one before, and the
     * crowded channel takes every other slot, so as few as possible end up together.
     */
    private static List<Video> spreadOut(List<Video> page, Video before) {
        List<Video> rest = new ArrayList<>(page.subList(0, page.size() - 1));
        Video last = page.get(page.size() - 1);
        List<Video> arranged = new ArrayList<>(page.size());
        Video previous = before;
        while (!rest.isEmpty()) {
            String crowded = mostLeft(rest);
            Video pick = null;
            for (Video video : rest) {
                if (video.channelTitle().equals(crowded) && (previous == null || !sameChannel(video, previous))) {
                    pick = video;
                    break;
                }
            }
            for (int i = 0; pick == null && i < rest.size(); i++) {
                if (previous == null || !sameChannel(rest.get(i), previous)) {
                    pick = rest.get(i);
                }
            }
            if (pick == null) {
                pick = rest.get(0);
            }
            rest.remove(pick);
            arranged.add(pick);
            previous = pick;
        }
        arranged.add(last);
        return arranged;
    }

    /** The channel with the most videos in the list (the earliest such channel on a tie). */
    private static String mostLeft(List<Video> videos) {
        Map<String, Integer> counts = new HashMap<>();
        String most = null;
        for (Video video : videos) {
            int count = counts.merge(video.channelTitle(), 1, Integer::sum);
            if (most == null || count > counts.get(most)) {
                most = video.channelTitle();
            }
        }
        return most;
    }

    /** One depth-first search for an order, allowing topic runs up to {@code topicLimit}. */
    private static final class Search {
        private final List<Video> rest;
        private final Video last;
        private final Video before;
        private final int topicLimit;
        private final boolean[] used;
        private final Video[] order;
        private final Map<String, Integer> channelsLeft = new HashMap<>();
        private int steps;

        Search(List<Video> page, Video before, int topicLimit) {
            this.rest = page.subList(0, page.size() - 1);
            this.last = page.get(page.size() - 1);
            this.before = before;
            this.topicLimit = topicLimit;
            this.used = new boolean[rest.size()];
            this.order = new Video[rest.size()];
            for (Video video : rest) {
                channelsLeft.merge(video.channelTitle(), 1, Integer::sum);
            }
        }

        List<Video> run() {
            if (!place(0)) {
                return null;
            }
            List<Video> arranged = new ArrayList<>(List.of(order));
            arranged.add(last);
            return arranged;
        }

        private boolean place(int slot) {
            if (slot == rest.size()) {
                return true;
            }
            if (!stillPossible(slot)) {
                return false;
            }
            Video previous = slot == 0 ? before : order[slot - 1];
            // When longer topic runs are allowed, videos that keep to MAX_TOPIC_RUN are still
            // tried first, so the order breaks the rule as little as it can.
            for (boolean shortRun : topicLimit > MAX_TOPIC_RUN ? new boolean[] {true, false} : new boolean[] {true}) {
                for (int i = 0; i < rest.size(); i++) {
                    if (used[i] || ++steps > MAX_STEPS) {
                        continue;
                    }
                    Video video = rest.get(i);
                    int run = topicRun(video, slot, previous);
                    if (!channelFits(video, slot, previous) || run > topicLimit || (run <= MAX_TOPIC_RUN) != shortRun) {
                        continue;
                    }
                    used[i] = true;
                    order[slot] = video;
                    channelsLeft.merge(video.channelTitle(), -1, Integer::sum);
                    if (place(slot + 1)) {
                        return true;
                    }
                    channelsLeft.merge(video.channelTitle(), 1, Integer::sum);
                    used[i] = false;
                }
            }
            return false;
        }

        private boolean channelFits(Video video, int slot, Video previous) {
            if (previous != null && sameChannel(video, previous)) {
                return false;
            }
            return slot != rest.size() - 1 || !sameChannel(video, last);
        }

        /** How long the video's topic run would be if it went in this slot. */
        private int topicRun(Video video, int slot, Video previous) {
            boolean beforeLast = slot == rest.size() - 1;
            // We only know the one video before the page, not how long its topic's run already
            // is, so assume the longest: the page then opens with another topic when it can.
            int run = 1;
            if (previous != null && previous.topicId() == video.topicId()) {
                run = slot == 0 ? MAX_TOPIC_RUN + 1 : topicRunEndingAt(slot - 1) + 1;
            }
            if (beforeLast && last.topicId() == video.topicId()) {
                run++;
            }
            return run;
        }

        private int topicRunEndingAt(int slot) {
            int run = 1;
            while (slot - run >= 0 && order[slot - run].topicId() == order[slot].topicId()) {
                run++;
            }
            if (slot - run < 0 && before != null && before.topicId() == order[slot].topicId()) {
                run = MAX_TOPIC_RUN + 1;
            }
            return run;
        }

        /**
         * False when one channel has too many videos left for the slots left (counting the fixed
         * last video): they'd have to touch somewhere, so there's no point searching further.
         */
        private boolean stillPossible(int slot) {
            int slots = rest.size() - slot + 1;
            for (Map.Entry<String, Integer> entry : channelsLeft.entrySet()) {
                int count = entry.getValue() + (entry.getKey().equals(last.channelTitle()) ? 1 : 0);
                if (count > (slots + 1) / 2) {
                    return false;
                }
            }
            return true;
        }
    }

    private static boolean sameChannel(Video a, Video b) {
        return Objects.equals(a.channelTitle(), b.channelTitle());
    }
}
