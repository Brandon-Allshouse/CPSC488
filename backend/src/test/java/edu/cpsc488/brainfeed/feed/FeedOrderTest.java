package edu.cpsc488.brainfeed.feed;

import edu.cpsc488.brainfeed.db.TestDatabase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

// Fresh first, the length filter and the variety reorder, against the real test database (see
// TestDatabase). "Fresh first", "Length filter" and "Variety" in docs/api.md.
class FeedOrderTest {

    static final Instant AS_OF = Instant.now().minusSeconds(60).truncatedTo(ChronoUnit.MILLIS);

    VideoRepository videos;
    int math;
    int algebra;
    int calculus;
    long user;
    long other;

    @BeforeEach
    void setUp() {
        videos = new VideoRepository(TestDatabase.get());
        TestDatabase.reset();
        math = TestDatabase.topicId("Math");
        algebra = TestDatabase.topicId("Algebra 2");
        calculus = TestDatabase.topicId("Calculus");
        user = TestDatabase.addUser("testuser");
        other = TestDatabase.addUser("otheruser");
        // 60 Math videos: 3 channels, 2 sub-topics (even ids Algebra 2), and lengths short (45 s),
        // long (600 s) or unknown, mixed so every combination shows up.
        TestDatabase.exec("""
                INSERT INTO videos (youtube_id, topic_id, title, channel_title, published_at, duration_seconds)
                SELECT 'vid' || lpad(g::text, 8, '0'),
                       CASE WHEN g % 2 = 0 THEN ? ELSE ? END,
                       'Video ' || g,
                       'Channel ' || (g % 3),
                       now(),
                       CASE (g / 2) % 3 WHEN 0 THEN 45 WHEN 1 THEN 600 END
                FROM generate_series(1, 60) g""", algebra, calculus);
    }

    private static int count(VideoLength length) {
        return (int) TestDatabase.number("SELECT count(*) FROM videos WHERE ? OR duration_seconds BETWEEN ? AND ?",
                length == VideoLength.ANY, length.minSeconds, length.maxSeconds);
    }

    static String id(int n) {
        return "vid%08d".formatted(n);
    }

    private List<String> signedIn(VideoLength length, int offset, int limit) {
        return ids(videos.page(List.of(math), FeedVotes.ofUser(user), length, AS_OF, 42, offset, limit));
    }

    private List<String> signedIn() {
        return signedIn(VideoLength.ANY, 0, 100);
    }

    private static List<String> ids(List<Video> page) {
        return page.stream().map(Video::youtubeId).toList();
    }

    private void watched(long userId, String youtubeId, Instant at) {
        TestDatabase.exec("INSERT INTO watch_history (user_id, youtube_id, watched_at) VALUES (?, ?, ?) "
                + "ON CONFLICT (user_id, youtube_id) DO UPDATE SET watched_at = EXCLUDED.watched_at",
                userId, youtubeId, at.atOffset(ZoneOffset.UTC));
    }

    // A quiz with this many questions under the video.
    private void quiz(String youtubeId, int questions) {
        String one = "{\"question\":\"Q?\",\"options\":[\"a\",\"b\",\"c\",\"d\"],\"answerIndex\":0,\"explanation\":\"E.\"}";
        TestDatabase.exec("INSERT INTO video_study (youtube_id, summary, questions, model) VALUES (?, 'Text.', CAST(? AS jsonb), 'test')",
                youtubeId, "[" + String.join(",", java.util.Collections.nCopies(questions, one)) + "]");
    }

    private void answer(long userId, String youtubeId, int question, Instant at) {
        TestDatabase.exec("INSERT INTO quiz_attempts (user_id, youtube_id, question_index, choice, correct, points, answered_at) "
                + "VALUES (?, ?, ?, 0, true, 10, ?)", userId, youtubeId, question, at.atOffset(ZoneOffset.UTC));
    }

    private static List<String> without(List<String> list, Set<String> gone) {
        return list.stream().filter(v -> !gone.contains(v)).toList();
    }

    // ---- Fresh first

    @Test
    void videosPlayedBeforeAsOfComeAfterEverythingElse() {
        List<String> before = signedIn();
        Set<String> played = Set.of(before.get(0), before.get(5), before.get(20));
        for (String v : played) {
            watched(user, v, AS_OF.minusSeconds(3600));
        }
        List<String> after = signedIn();
        assertEquals(60, after.size());
        // the rest keep their order, and the played ones follow in theirs
        assertEquals(without(before, played), after.subList(0, 57));
        assertEquals(before.stream().filter(played::contains).toList(), after.subList(57, 60));
    }

    @Test
    void aFinishedQuizCountsAsSeenButAHalfFinishedOneDoesnt() {
        List<String> before = signedIn();
        String finished = before.get(0);
        String half = before.get(1);
        quiz(finished, 2);
        quiz(half, 2);
        answer(user, finished, 0, AS_OF.minusSeconds(60));
        answer(user, finished, 1, AS_OF.minusSeconds(30));
        answer(user, half, 0, AS_OF.minusSeconds(60));
        List<String> after = signedIn();
        assertEquals(finished, after.get(59));
        assertEquals(half, after.get(0));
    }

    @Test
    void playsAndAnswersWhileScrollingDontMoveThePages() {
        List<String> before = signedIn();
        // all newer than asOf, as anything done after the first page loaded is
        watched(user, before.get(0), AS_OF.plusSeconds(5));
        quiz(before.get(1), 1);
        answer(user, before.get(1), 0, AS_OF.plusSeconds(10));
        assertEquals(before, signedIn());
    }

    @Test
    void anotherUsersHistoryNeverChangesMyOrder() {
        List<String> before = signedIn();
        watched(other, before.get(0), AS_OF.minusSeconds(3600));
        quiz(before.get(1), 1);
        answer(other, before.get(1), 0, AS_OF.minusSeconds(3600));
        assertEquals(before, signedIn());
    }

    @Test
    void guestsGetTheSameOrderAsBefore() {
        List<String> plain = ids(videos.page(List.of(math), 42, 0, 100));
        List<String> guestWithVotes = ids(videos.page(List.of(math),
                FeedVotes.ofGuest(Set.of(id(7)), Set.of()), VideoLength.ANY, null, 42, 0, 100));
        // a user's history is never applied to a guest, and the guest order is the plain shuffle
        watched(user, plain.get(0), AS_OF.minusSeconds(3600));
        assertEquals(plain, ids(videos.page(List.of(math), 42, 0, 100)));
        assertEquals(guestWithVotes, ids(videos.page(List.of(math),
                FeedVotes.ofGuest(Set.of(id(7)), Set.of()), VideoLength.ANY, null, 42, 0, 100)));
        // a guest with only likes gets the plain shuffle
        assertEquals(plain, ids(videos.page(List.of(math),
                FeedVotes.ofGuest(Set.of(), Set.of(id(7))), VideoLength.ANY, null, 42, 0, 100)));
        // and a signed-in viewer with no history gets that same shuffle
        assertEquals(plain, ids(videos.page(List.of(math), FeedVotes.ofUser(other), VideoLength.ANY, AS_OF, 42, 0, 100)));
    }

    @Test
    void aSeenVideoIsNeverPulledUpByABoost() {
        FeedBoost boost = new FeedBoost(algebra, "Practice: Algebra 2", false, 1);
        List<String> boostedBefore = ids(videos.page(List.of(math), FeedVotes.ofUser(user), List.of(boost), AS_OF, 42, 0, 100));
        // watch every Algebra 2 video: nothing is left to bring forward, and they all go last
        Set<String> algebraIds = new HashSet<>();
        for (int n = 2; n <= 60; n += 2) {
            algebraIds.add(id(n));
            watched(user, id(n), AS_OF.minusSeconds(3600));
        }
        List<Video> after = videos.page(List.of(math), FeedVotes.ofUser(user), List.of(boost), AS_OF, 42, 0, 100);
        assertTrue(after.stream().allMatch(v -> v.boost() == null));
        assertTrue(after.subList(30, 60).stream().allMatch(v -> algebraIds.contains(v.youtubeId())));
        assertNotEquals(boostedBefore, ids(after));
    }

    @Test
    void theFeedNeverRunsDryWhenEverythingIsSeen() {
        for (int n = 1; n <= 60; n++) {
            watched(user, id(n), AS_OF.minusSeconds(3600));
        }
        assertEquals(60, signedIn().size());
    }

    // ---- Length filter

    private static void assertLengths(List<Video> page, VideoLength length) {
        assertFalse(page.isEmpty());
        for (Video v : page) {
            Integer seconds = v.durationSeconds();
            switch (length) {
                case SHORT -> assertTrue(seconds != null && seconds <= VideoLength.SHORT_MAX_SECONDS, v.youtubeId());
                case LONG -> assertTrue(seconds != null && seconds > VideoLength.SHORT_MAX_SECONDS, v.youtubeId());
                case ANY -> { }
            }
        }
    }

    @Test
    void theLengthFilterWorksOnEveryKindOfFeed() {
        FeedBoost boost = new FeedBoost(algebra, "Practice: Algebra 2", false, 1);
        for (VideoLength length : VideoLength.values()) {
            List<List<Video>> pages = List.of(
                    videos.page(List.of(math), length, 42, 0, 100),
                    videos.page(List.of(math), FeedVotes.ofGuest(Set.of(id(3)), Set.of()), length, null, 42, 0, 100),
                    videos.page(List.of(math), FeedVotes.ofUser(user), length, AS_OF, 42, 0, 100),
                    videos.page(List.of(math), FeedVotes.ofUser(user), List.of(boost), AS_OF, length, 42, 0, 100));
            for (List<Video> page : pages) {
                assertLengths(page, length);
                // the guest who disliked one video may be missing it
                int expected = count(length);
                assertTrue(page.size() == expected || page.size() == expected - 1, length + ": " + page.size());
            }
        }
    }

    @Test
    void unknownLengthsOnlyShowUnderAny() {
        Set<String> filtered = new HashSet<>(signedIn(VideoLength.SHORT, 0, 100));
        filtered.addAll(signedIn(VideoLength.LONG, 0, 100));
        assertEquals(TestDatabase.number("SELECT count(*) FROM videos WHERE duration_seconds IS NOT NULL"), filtered.size());
        assertTrue(filtered.size() < 60);
        assertEquals(60, signedIn(VideoLength.ANY, 0, 100).size());
    }

    @Test
    void aMinuteIsShortAndASecondMoreIsLong() {
        TestDatabase.exec("UPDATE videos SET duration_seconds = 60 WHERE youtube_id = ?", id(1));
        TestDatabase.exec("UPDATE videos SET duration_seconds = 61 WHERE youtube_id = ?", id(4));
        assertTrue(signedIn(VideoLength.SHORT, 0, 100).contains(id(1)));
        assertTrue(signedIn(VideoLength.LONG, 0, 100).contains(id(4)));
        assertFalse(signedIn(VideoLength.SHORT, 0, 100).contains(id(4)));
    }

    @Test
    void theFilterKeepsTheShuffle() {
        List<String> any = signedIn();
        List<String> shorts = signedIn(VideoLength.SHORT, 0, 100);
        assertEquals(any.stream().filter(shorts::contains).toList(), shorts);
    }

    // ---- Paging, everything combined

    /**
     * Pages the way FeedController does: from offset - 1 (the previous page's last video) with a
     * lookahead, then the variety reorder. Returns every page's videos in order.
     */
    private List<List<Video>> pageThrough(FeedVotes votes, List<FeedBoost> boosts, Instant asOf, VideoLength length, long seed) {
        List<List<Video>> pages = new ArrayList<>();
        for (int page = 0; page <= FeedController.MAX_PAGE; page++) {
            int offset = page * FeedController.PAGE_SIZE;
            int from = Math.max(0, offset - 1);
            int limit = FeedController.PAGE_SIZE + 1 + (offset - from);
            List<Video> found = votes.userId() == null
                    ? videos.page(List.of(math), votes, length, asOf, seed, from, limit)
                    : videos.page(List.of(math), votes, boosts, asOf, length, seed, from, limit);
            FeedController.FeedPage shown = FeedController.toPage(FeedController.withVariety(found, offset > from), page, false, asOf);
            pages.add(shown.videos());
            if (shown.nextPage() == null) {
                return pages;
            }
        }
        throw new AssertionError("never ended");
    }

    private void everythingAtOnce() {
        watched(user, id(10), AS_OF.minusSeconds(3600));
        watched(user, id(11), AS_OF.minusSeconds(1800));
        quiz(id(12), 1);
        answer(user, id(12), 0, AS_OF.minusSeconds(600));
        videos.saveFeedback(user, id(13), "disliked");
        videos.saveFeedback(user, id(14), "disliked");
    }

    @Test
    void pagesWithEverythingCombinedNeitherRepeatNorSkip() {
        everythingAtOnce();
        List<FeedBoost> boosts = List.of(new FeedBoost(algebra, "Toward level 2", true, 2));
        for (VideoLength length : VideoLength.values()) {
            for (long seed = 1; seed <= 5; seed++) {
                List<String> whole = ids(videos.page(List.of(math), FeedVotes.ofUser(user), boosts, AS_OF, length, seed, 0, 100));
                List<String> paged = pageThrough(FeedVotes.ofUser(user), boosts, AS_OF, length, seed).stream()
                        .flatMap(p -> p.stream().map(Video::youtubeId)).toList();
                assertEquals(whole.size(), paged.size(), length + " seed " + seed);
                assertEquals(Set.copyOf(whole), Set.copyOf(paged), length + " seed " + seed);
                // every page holds exactly the videos the query put there, only reordered
                for (int start = 0; start < whole.size(); start += FeedController.PAGE_SIZE) {
                    int end = Math.min(start + FeedController.PAGE_SIZE, whole.size());
                    assertEquals(Set.copyOf(whole.subList(start, end)), Set.copyOf(paged.subList(start, end)));
                }
                assertFalse(paged.contains(id(13)));
            }
        }
    }

    @Test
    void pagesStayTheSameWhenTheViewerPlaysAndAnswersMidSession() {
        everythingAtOnce();
        List<FeedBoost> boosts = List.of(new FeedBoost(algebra, "Toward level 2", true, 2));
        List<List<Video>> first = pageThrough(FeedVotes.ofUser(user), boosts, AS_OF, VideoLength.ANY, 9);
        // play and finish a quiz on the first page's videos, as someone scrolling would
        for (Video v : first.get(0)) {
            watched(user, v.youtubeId(), AS_OF.plusSeconds(30));
        }
        quiz(first.get(1).get(0).youtubeId(), 1);
        answer(user, first.get(1).get(0).youtubeId(), 0, AS_OF.plusSeconds(40));
        assertEquals(first, pageThrough(FeedVotes.ofUser(user), boosts, AS_OF, VideoLength.ANY, 9));
    }

    // ---- Variety

    @Test
    void noTwoVideosFromOneChannelInARowEvenAcrossPages() {
        // 20 channels of 3 videos, so no page can be crowded by one channel and it's always possible
        TestDatabase.exec("UPDATE videos SET channel_title = 'Channel ' || (substr(youtube_id, 4)::int % 20)");
        for (long seed = 1; seed <= 10; seed++) {
            for (FeedVotes votes : List.of(FeedVotes.NONE, FeedVotes.ofUser(user))) {
                List<Video> feed = pageThrough(votes, List.of(), AS_OF, VideoLength.ANY, seed).stream()
                        .flatMap(List::stream).toList();
                assertEquals(60, feed.size());
                for (int i = 1; i < feed.size(); i++) {
                    assertNotEquals(feed.get(i - 1).channelTitle(), feed.get(i).channelTitle(), "seed " + seed + " at " + i);
                }
            }
        }
    }

    // How often two neighbours share a channel, and how often three in a row share a topic.
    private static int[] repeats(List<Video> feed) {
        int channels = 0;
        int topicRuns = 0;
        for (int i = 1; i < feed.size(); i++) {
            if (feed.get(i - 1).channelTitle().equals(feed.get(i).channelTitle())) {
                channels++;
            }
            if (i >= 2 && feed.get(i - 2).topicId() == feed.get(i).topicId() && feed.get(i - 1).topicId() == feed.get(i).topicId()) {
                topicRuns++;
            }
        }
        return new int[] {channels, topicRuns};
    }

    @Test
    void varietyCutsRepeatsOfChannelsAndTopics() {
        // 5 channels and 3 topics, mixed independently. Some random pages can't avoid every repeat
        // (7 of 10 from one topic, say), so this compares against the query's own order over 10 seeds.
        TestDatabase.exec("""
                UPDATE videos SET channel_title = 'Channel ' || (substr(youtube_id, 4)::int % 5),
                                  topic_id = (ARRAY[?, ?, ?])[substr(youtube_id, 4)::int % 3 + 1]""",
                algebra, calculus, TestDatabase.topicId("Arithmetic"));
        int[] plain = {0, 0};
        int[] varied = {0, 0};
        for (long seed = 1; seed <= 10; seed++) {
            int[] before = repeats(videos.page(List.of(math), seed, 0, 100));
            int[] after = repeats(pageThrough(FeedVotes.NONE, List.of(), null, VideoLength.ANY, seed).stream()
                    .flatMap(List::stream).toList());
            for (int k = 0; k < 2; k++) {
                plain[k] += before[k];
                varied[k] += after[k];
            }
        }
        // by chance about 1 in 5 neighbours share a channel and 1 in 9 triples a topic
        assertTrue(plain[0] > 60 && plain[1] > 30, "plain " + plain[0] + ", " + plain[1]);
        assertTrue(varied[0] * 10 < plain[0], "channels: " + plain[0] + " before, " + varied[0] + " after");
        assertTrue(varied[1] * 4 < plain[1], "topic runs: " + plain[1] + " before, " + varied[1] + " after");
    }

    @Test
    void everyPageIsFullButTheLast() {
        int total = count(VideoLength.SHORT);
        List<List<Video>> pages = pageThrough(FeedVotes.NONE, List.of(), null, VideoLength.SHORT, 3);
        assertEquals((total + FeedController.PAGE_SIZE - 1) / FeedController.PAGE_SIZE, pages.size());
        for (int i = 0; i < pages.size() - 1; i++) {
            assertEquals(FeedController.PAGE_SIZE, pages.get(i).size());
        }
        assertEquals(total, pages.stream().mapToInt(List::size).sum());
    }

    @Test
    void aPagePastTheEndIsEmpty() {
        List<Video> found = videos.page(List.of(math), FeedVotes.ofUser(user), VideoLength.ANY, AS_OF, 1, 59, 12);
        assertEquals(1, found.size());
        FeedController.FeedPage page = FeedController.toPage(FeedController.withVariety(found, true), 6, false, AS_OF);
        assertTrue(page.videos().isEmpty());
        assertNull(page.nextPage());
    }
}
