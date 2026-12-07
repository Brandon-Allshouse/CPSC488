package edu.cpsc488.brainfeed.feed;

import edu.cpsc488.brainfeed.ApiException;
import edu.cpsc488.brainfeed.db.TestDatabase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// Runs against the real test database (see TestDatabase).
class VideoRepositoryTest {

    VideoRepository videos;
    int math;
    int algebra;
    int space;
    long user;
    long other;

    @BeforeEach
    void setUp() {
        videos = new VideoRepository(TestDatabase.get());
        TestDatabase.reset();
        math = TestDatabase.topicId("Math");
        algebra = TestDatabase.topicId("Algebra 2");
        space = TestDatabase.topicId("Space");
        user = TestDatabase.addUser("testuser");
        other = TestDatabase.addUser("otheruser");
    }

    static Video video(String id, int topicId, String title) {
        return new Video(id, title, "Test Channel", topicId, OffsetDateTime.parse("2026-01-15T10:00:00Z"));
    }

    @Test
    void savingKeepsExistingVideosAsTheyAre() {
        videos.saveAll(List.of(video("video000001", math, "First title")));
        videos.saveAll(List.of(video("video000001", math, "Changed title"), video("video000002", math, "Second")));
        assertEquals("First title", TestDatabase.text("SELECT title FROM videos WHERE youtube_id = 'video000001'"));
        assertEquals(2, TestDatabase.number("SELECT count(*) FROM videos"));
    }

    @Test
    void videoLengthsAreSavedAndComeBackInTheFeed() {
        videos.saveAll(List.of(video("video000001", math, "Long lesson").withDuration(3720),
                video("video000002", math, "No length yet")));
        List<Video> page = videos.page(List.of(math), 1, 0, 10);
        assertEquals(Integer.valueOf(3720), page.stream().filter(v -> v.youtubeId().equals("video000001"))
                .findFirst().orElseThrow().durationSeconds());
        assertEquals(null, page.stream().filter(v -> v.youtubeId().equals("video000002"))
                .findFirst().orElseThrow().durationSeconds());
    }

    @Test
    void aRefreshFillsInAMissingLengthButChangesNothingElse() {
        videos.saveAll(List.of(video("video000001", math, "First title")));
        videos.saveAll(List.of(video("video000001", math, "Changed title").withDuration(185)));
        assertEquals(185, TestDatabase.number("SELECT duration_seconds FROM videos WHERE youtube_id = 'video000001'"));
        assertEquals("First title", TestDatabase.text("SELECT title FROM videos WHERE youtube_id = 'video000001'"));
    }

    @Test
    void aKnownLengthIsntOverwrittenOrWiped() {
        videos.saveAll(List.of(video("video000001", math, "Lesson").withDuration(185)));
        videos.saveAll(List.of(video("video000001", math, "Lesson").withDuration(999)));
        videos.saveAll(List.of(video("video000001", math, "Lesson")));
        assertEquals(185, TestDatabase.number("SELECT duration_seconds FROM videos WHERE youtube_id = 'video000001'"));
    }

    @Test
    void theDatabaseRefusesImpossibleLengths() {
        assertThrows(RuntimeException.class,
                () -> videos.saveAll(List.of(video("video000001", math, "Too long").withDuration(90_000))));
    }

    @Test
    void bannedVideosAreNeverSavedAgain() {
        TestDatabase.exec("INSERT INTO banned_videos (youtube_id, reason) VALUES ('video000001', 'spam')");
        videos.saveAll(List.of(video("video000001", math, "Banned"), video("video000002", math, "Fine")));
        assertEquals(1, TestDatabase.number("SELECT count(*) FROM videos"));
    }

    @Test
    void aSubjectsFeedIncludesItsSubSubjects() {
        videos.saveAll(List.of(video("video000001", math, "Math"), video("video000002", algebra, "Algebra"),
                video("video000003", space, "Space")));
        List<Video> page = videos.page(List.of(math), 1, 0, 10);
        assertEquals(2, page.size());
        assertTrue(page.stream().noneMatch(v -> v.topicId() == space));
    }

    @Test
    void aTypedTopicUnderASubSubjectShowsUpForItsSubject() {
        // Cybersecurity > Security Certifications > CISSP: picking either of the top two brings CISSP in
        int cybersecurity = TestDatabase.topicId("Cybersecurity");
        int certs = TestDatabase.topicId("Security Certifications");
        int cissp = (int) TestDatabase.number("INSERT INTO topics (parent_id, name, search_query, source, reviewed_at) "
                + "VALUES (?, 'CISSP', 'cissp exam prep', 'ai', now()) RETURNING id", certs);
        videos.saveAll(List.of(video("video000001", cissp, "CISSP"), video("video000002", certs, "Certs"),
                video("video000003", math, "Math")));
        assertEquals(List.of("video000001", "video000002"), ids(videos.page(List.of(cybersecurity), 1, 0, 10)));
        assertEquals(List.of("video000001", "video000002"), ids(videos.page(List.of(certs), 1, 0, 10)));
        assertEquals(List.of("video000001"), ids(videos.page(List.of(cissp), 1, 0, 10)));
    }

    // SECURITY.md gap 17: picking a subject never brings in someone else's unreviewed topic.
    @Test
    void aTopicWaitingForReviewOnlyReachesItsFollowersFeeds() {
        int comets = (int) TestDatabase.number("INSERT INTO topics (parent_id, name, search_query, source, created_by) "
                + "VALUES (?, 'Comets', 'comets', 'ai', ?) RETURNING id", space, user);
        TestDatabase.exec("INSERT INTO user_interests (user_id, topic_id) VALUES (?, ?)", user, comets);
        videos.saveAll(List.of(video("video000001", comets, "Comet tails"), video("video000002", space, "Planets")));

        assertEquals(List.of("video000001", "video000002"), ids(videos.page(List.of(space), FeedVotes.ofUser(user), 1, 0, 10)));
        assertEquals(List.of("video000002"), ids(videos.page(List.of(space), FeedVotes.ofUser(other), 1, 0, 10)));
        // a guest, with and without votes
        assertEquals(List.of("video000002"), ids(videos.page(List.of(space), 1, 0, 10)));
        assertEquals(List.of("video000002"), ids(videos.page(List.of(space),
                FeedVotes.ofGuest(Set.of("video000009"), Set.of()), 1, 0, 10)));
    }

    @Test
    void aHeldTopicDropsOutOfOtherFeedsAndAnApprovedOneComesBack() {
        int comets = (int) TestDatabase.number("INSERT INTO topics (parent_id, name, search_query, source, reviewed_at, "
                + "held_for_admin) VALUES (?, 'Comets', 'comets', 'ai', now(), true) RETURNING id", space);
        videos.saveAll(List.of(video("video000001", comets, "Comet tails")));
        assertEquals(List.of(), ids(videos.page(List.of(space), FeedVotes.ofUser(other), 1, 0, 10)));
        TestDatabase.exec("UPDATE topics SET held_for_admin = false WHERE id = ?", comets);
        assertEquals(List.of("video000001"), ids(videos.page(List.of(space), FeedVotes.ofUser(other), 1, 0, 10)));
        assertEquals(List.of("video000001"), ids(videos.page(List.of(space), 1, 0, 10)));
    }

    private static List<String> ids(List<Video> page) {
        return page.stream().map(Video::youtubeId).sorted().toList();
    }

    @Test
    void theSameSeedGivesTheSameOrderAndPagesDontOverlap() {
        List<Video> many = new ArrayList<>();
        for (int i = 0; i < 25; i++) {
            many.add(video(String.format("video%06d", i), math, "Video " + i));
        }
        videos.saveAll(many);
        List<String> first = videos.page(List.of(math), 42, 0, 10).stream().map(Video::youtubeId).toList();
        assertEquals(first, videos.page(List.of(math), 42, 0, 10).stream().map(Video::youtubeId).toList());
        List<String> second = videos.page(List.of(math), 42, 10, 10).stream().map(Video::youtubeId).toList();
        assertTrue(second.stream().noneMatch(first::contains));
        assertNotEquals(first, videos.page(List.of(math), 7, 0, 10).stream().map(Video::youtubeId).toList());
    }

    @Test
    void feedbackIsPrivateToEachUser() {
        videos.saveAll(List.of(video("video000001", math, "Liked one"), video("video000002", math, "Disliked one")));
        assertTrue(videos.saveFeedback(user, "video000001", "liked"));
        assertTrue(videos.saveFeedback(user, "video000002", "disliked"));
        assertTrue(videos.saveFeedback(other, "video000002", "liked"));
        assertEquals(List.of("video000001"), videos.findFeedback(user, "liked").stream().map(SavedVideo::youtubeId).toList());
        assertEquals(List.of("video000002"), videos.findFeedback(user, "disliked").stream().map(SavedVideo::youtubeId).toList());
        assertEquals(List.of("video000002"), videos.findFeedback(other, "liked").stream().map(SavedVideo::youtubeId).toList());
    }

    @Test
    void changingAndClearingFeedback() {
        videos.saveAll(List.of(video("video000001", math, "Video")));
        videos.saveFeedback(user, "video000001", "liked");
        videos.saveFeedback(user, "video000001", "disliked");
        assertTrue(videos.findFeedback(user, "liked").isEmpty());
        assertEquals(1, videos.findFeedback(user, "disliked").size());
        videos.clearFeedback(user, "video000001");
        assertTrue(videos.findFeedback(user, "disliked").isEmpty());
    }

    @Test
    void feedbackForAVideoWeDontHaveIsRefused() {
        assertFalse(videos.saveFeedback(user, "unknown0001", "liked"));
    }

    // Fills the user's votes up to the cap straight in the database, which is much faster than
    // 1,000 saveFeedback calls.
    private void voteOnManyVideos(long userId, int count) {
        TestDatabase.exec("""
                INSERT INTO videos (youtube_id, topic_id, title, channel_title, published_at)
                SELECT 'many' || lpad(g::text, 7, '0'), ?, 'Video', 'Test Channel', now()
                FROM generate_series(1, ?) g
                ON CONFLICT DO NOTHING""", math, count);
        TestDatabase.exec("""
                INSERT INTO user_video_feedback (user_id, youtube_id, feedback)
                SELECT ?, 'many' || lpad(g::text, 7, '0'), 'liked' FROM generate_series(1, ?) g""", userId, count);
    }

    @Test
    void newVotesAreRefusedPastTheCapButOldOnesCanStillChange() {
        voteOnManyVideos(user, VideoRepository.MAX_VOTES);
        videos.saveAll(List.of(video("video000001", math, "One too many")));

        ApiException full = assertThrows(ApiException.class,
                () -> videos.saveFeedback(user, "video000001", "liked"));
        assertEquals(409, full.status());
        assertTrue(videos.saveFeedback(user, "many0000001", "disliked"));
        assertEquals("disliked", TestDatabase.text(
                "SELECT feedback FROM user_video_feedback WHERE user_id = ? AND youtube_id = 'many0000001'", user));
        // a video we don't have is still "not found", not "full"
        assertFalse(videos.saveFeedback(user, "unknown0001", "liked"));
        // the cap is per user
        assertTrue(videos.saveFeedback(other, "video000001", "liked"));
    }

    @Test
    void clearingAVoteMakesRoomForANewOne() {
        voteOnManyVideos(user, VideoRepository.MAX_VOTES);
        videos.saveAll(List.of(video("video000001", math, "New one")));
        videos.clearFeedback(user, "many0000001");
        assertTrue(videos.saveFeedback(user, "video000001", "liked"));
    }

    @Test
    void parallelVotesCantGoPastTheCap() throws Exception {
        voteOnManyVideos(user, VideoRepository.MAX_VOTES - 5);
        List<Video> fresh = new ArrayList<>();
        for (int i = 1; i <= 20; i++) {
            fresh.add(video("fresh%06d".formatted(i), math, "Fresh " + i));
        }
        videos.saveAll(fresh);
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<?>> results = new ArrayList<>();
            for (Video v : fresh) {
                results.add(pool.submit(() -> {
                    try {
                        videos.saveFeedback(user, v.youtubeId(), "disliked");
                    } catch (ApiException e) {
                        // the ones past the cap are refused
                    }
                }));
            }
            for (Future<?> result : results) {
                result.get();
            }
        } finally {
            pool.shutdown();
        }
        assertEquals(VideoRepository.MAX_VOTES,
                TestDatabase.number("SELECT count(*) FROM user_video_feedback WHERE user_id = ?", user));
    }

    // --- thumbs in the feed ---

    /** 100 videos from "Good Channel" (good...) and 100 from "Bad Channel" (bad...), all in Math. */
    private void twoChannels() {
        List<Video> all = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            all.add(new Video("good%07d".formatted(i), "Good " + i, "Good Channel", math, OffsetDateTime.parse("2026-01-15T10:00:00Z")));
            all.add(new Video("bad%08d".formatted(i), "Bad " + i, "Bad Channel", math, OffsetDateTime.parse("2026-01-15T10:00:00Z")));
        }
        videos.saveAll(all);
    }

    private List<String> feedIds(FeedVotes votes, int limit) {
        return videos.page(List.of(math), votes, 42, 0, limit).stream().map(Video::youtubeId).toList();
    }

    private static long fromBad(List<String> ids) {
        return ids.stream().filter(id -> id.startsWith("bad")).count();
    }

    @Test
    void noVotesIsTheSameAsThePlainFeed() {
        twoChannels();
        List<String> plain = videos.page(List.of(math), 42, 0, 50).stream().map(Video::youtubeId).toList();
        assertEquals(plain, feedIds(FeedVotes.NONE, 50));
        assertEquals(plain, feedIds(FeedVotes.ofUser(user), 50));
    }

    @Test
    void aDislikedVideoIsLeftOutOfThatUsersFeedOnly() {
        twoChannels();
        videos.saveFeedback(user, "good0000001", "disliked");
        assertFalse(feedIds(FeedVotes.ofUser(user), 500).contains("good0000001"));
        assertEquals(199, feedIds(FeedVotes.ofUser(user), 500).size());
        assertTrue(feedIds(FeedVotes.ofUser(other), 500).contains("good0000001"));
        assertTrue(feedIds(FeedVotes.NONE, 500).contains("good0000001"));
    }

    /** How many of the top 20 videos are from Bad Channel, added up over 10 seeds so one lucky shuffle can't decide. */
    private long badInTop20(FeedVotes votes) {
        long total = 0;
        for (long seed = 1; seed <= 10; seed++) {
            total += fromBad(videos.page(List.of(math), votes, seed, 0, 20).stream().map(Video::youtubeId).toList());
        }
        return total;
    }

    @Test
    void aDislikedChannelComesUpLessButIsntHidden() {
        twoChannels();
        long before = badInTop20(FeedVotes.ofUser(user));
        videos.saveFeedback(user, "bad00000001", "disliked");
        long after = badInTop20(FeedVotes.ofUser(user));
        // Out of 200 top-20 spots, about 100 go to each channel without votes. One dislike leaves
        // Bad Channel about 40 (each of its videos beats a Good one only 1 time in 5).
        assertTrue(before >= 80, "before: " + before);
        assertTrue(after < before / 2, "before " + before + ", after " + after);
        assertTrue(after > 0, "less, not never");
        // everything except the disliked video is still somewhere in the feed
        assertEquals(199, feedIds(FeedVotes.ofUser(user), 500).size());
    }

    @Test
    void moreDislikesPushAChannelFurtherDown() {
        twoChannels();
        videos.saveFeedback(user, "bad00000001", "disliked");
        long oneDislike = badInTop20(FeedVotes.ofUser(user));
        videos.saveFeedback(user, "bad00000002", "disliked");
        videos.saveFeedback(user, "bad00000003", "disliked");
        assertTrue(badInTop20(FeedVotes.ofUser(user)) < oneDislike);
    }

    @Test
    void aLikeFromTheSameChannelCancelsADislike() {
        twoChannels();
        List<String> plain = feedIds(FeedVotes.NONE, 200);
        videos.saveFeedback(user, "bad00000001", "disliked");
        videos.saveFeedback(user, "bad00000002", "liked");
        List<String> expected = plain.stream().filter(id -> !id.equals("bad00000001")).toList();
        assertEquals(expected, feedIds(FeedVotes.ofUser(user), 200));
    }

    @Test
    void pagesWithVotesDontOverlapAndKeepTheirOrder() {
        twoChannels();
        videos.saveFeedback(user, "bad00000001", "disliked");
        FeedVotes votes = FeedVotes.ofUser(user);
        List<String> all = feedIds(votes, 500);
        List<String> paged = new ArrayList<>();
        for (int offset = 0; offset < 200; offset += 10) {
            videos.page(List.of(math), votes, 42, offset, 10).forEach(v -> paged.add(v.youtubeId()));
        }
        assertEquals(all, paged);
    }

    @Test
    void aGuestsVotesWorkTheSameWay() {
        twoChannels();
        videos.saveFeedback(user, "bad00000001", "disliked");
        List<String> signedIn = feedIds(FeedVotes.ofUser(user), 200);
        assertEquals(signedIn, feedIds(FeedVotes.ofGuest(Set.of("bad00000001"), Set.of()), 200));
        // a guest's like cancels their dislike the same way
        assertEquals(feedIds(FeedVotes.NONE, 200).stream().filter(id -> !id.equals("bad00000001")).toList(),
                feedIds(FeedVotes.ofGuest(Set.of("bad00000001"), Set.of("bad00000002")), 200));
    }

    @Test
    void aGuestsVotesForVideosWeDontHaveChangeNothing() {
        twoChannels();
        assertEquals(feedIds(FeedVotes.NONE, 200),
                feedIds(FeedVotes.ofGuest(Set.of("unknown0001"), Set.of("unknown0002")), 200));
    }

    // The feed with no votes, minus the given videos: what a voter's feed should match when votes only hide those.
    private List<String> plainWithout(String... hidden) {
        List<String> gone = List.of(hidden);
        return feedIds(FeedVotes.NONE, 200).stream().filter(id -> !gone.contains(id)).toList();
    }

    @Test
    void moreLikesThanDislikesDontPushAChannelUp() {
        twoChannels();
        videos.saveFeedback(user, "bad00000001", "disliked");
        videos.saveFeedback(user, "bad00000002", "liked");
        videos.saveFeedback(user, "bad00000003", "liked");
        assertEquals(plainWithout("bad00000001"), feedIds(FeedVotes.ofUser(user), 200));
    }

    @Test
    void anotherUsersDislikesDontChangeMyOrder() {
        twoChannels();
        videos.saveFeedback(other, "bad00000001", "disliked");
        assertEquals(plainWithout(), feedIds(FeedVotes.ofUser(user), 200));
    }

    @Test
    void aGuestWithOnlyLikesGetsThePlainOrder() {
        twoChannels();
        assertEquals(plainWithout(), feedIds(FeedVotes.ofGuest(Set.of(), Set.of("bad00000001")), 200));
    }

    @Test
    void dislikesStopCountingAtTheCap() {
        twoChannels();
        for (int i = 1; i <= VideoRepository.MAX_CHANNEL_DISLIKES; i++) {
            videos.saveFeedback(user, "bad%08d".formatted(i), "disliked");
        }
        List<String> atCap = feedIds(FeedVotes.ofUser(user), 200);
        String oneMore = "bad%08d".formatted(VideoRepository.MAX_CHANNEL_DISLIKES + 1);
        videos.saveFeedback(user, oneMore, "disliked");
        assertEquals(atCap.stream().filter(id -> !id.equals(oneMore)).toList(), feedIds(FeedVotes.ofUser(user), 200));
    }

    @Test
    void aDislikeInASubSubjectHidesItFromTheSubjectsFeed() {
        videos.saveAll(List.of(video("video000001", algebra, "Algebra lesson"), video("video000002", math, "Math lesson")));
        videos.saveFeedback(user, "video000001", "disliked");
        assertEquals(List.of("video000002"), ids(videos.page(List.of(math), FeedVotes.ofUser(user), 1, 0, 10)));
    }

    @Test
    void aVideoInBothGuestListsCountsAsDisliked() {
        twoChannels();
        FeedVotes both = FeedVotes.ofGuest(Set.of("good0000001"), Set.of("good0000001"));
        assertTrue(both.guestLiked().isEmpty());
        assertFalse(feedIds(both, 500).contains("good0000001"));
    }

    // ---- Mastery boosts ("Mastery in the feed" in docs/api.md)

    static final Instant AS_OF = Instant.now().truncatedTo(ChronoUnit.MILLIS);

    // 60 plain Calculus videos and 5 Algebra 2 ones to bring forward, all under Math.
    private void boostFixture() {
        TestDatabase.exec("INSERT INTO videos (youtube_id, topic_id, title, channel_title, published_at) "
                + "SELECT 'calc' || lpad(g::text, 7, '0'), ?, 'Calculus', 'Calc Channel', now() FROM generate_series(1, 60) g",
                TestDatabase.topicId("Calculus"));
        TestDatabase.exec("INSERT INTO videos (youtube_id, topic_id, title, channel_title, published_at) "
                + "SELECT 'alge' || lpad(g::text, 7, '0'), ?, 'Algebra', 'Algebra Channel', now() FROM generate_series(1, 5) g",
                algebra);
    }

    private static List<String> inOrder(List<Video> page) {
        return page.stream().map(Video::youtubeId).toList();
    }

    private List<Video> boosted(List<FeedBoost> boosts, long seed, int offset, int limit) {
        return videos.page(List.of(math), FeedVotes.ofUser(user), boosts, AS_OF, seed, offset, limit);
    }

    private FeedBoost towardAlgebra(boolean unansweredOnly) {
        return new FeedBoost(algebra, "Toward level 2", unansweredOnly, unansweredOnly ? 2 : 1);
    }

    @Test
    void noBoostsIsTheSameAsTheFeedWithVotes() {
        boostFixture();
        videos.saveFeedback(user, "calc0000001", "disliked");
        assertEquals(inOrder(videos.page(List.of(math), FeedVotes.ofUser(user), 5, 0, 100)), inOrder(boosted(List.of(), 5, 0, 100)));
        // and a guest never gets boosts, even if some are passed
        assertEquals(inOrder(videos.page(List.of(math), FeedVotes.NONE, 5, 0, 100)),
                inOrder(videos.page(List.of(math), FeedVotes.NONE, List.of(towardAlgebra(false)), AS_OF, 5, 0, 100)));
    }

    @Test
    void aBoostedTopicComesUpSoonerButOnlyAboutOneCardInFourIsPulled() {
        boostFixture();
        for (long seed = 1; seed <= 10; seed++) {
            List<Video> feed = boosted(List.of(towardAlgebra(false)), seed, 0, 100);
            assertEquals(65, feed.size());
            int lastAlgebra = 0;
            int pulled = 0;
            for (int i = 0; i < feed.size(); i++) {
                Video video = feed.get(i);
                if (video.topicId() == algebra) {
                    lastAlgebra = i;
                }
                if (video.boost() != null) {
                    pulled++;
                    assertEquals(algebra, video.topicId());
                    assertEquals("Toward level 2", video.boost());
                }
            }
            // the n-th Algebra video is at most about 5n + 3 cards in, so all five are in the first 25
            assertTrue(lastAlgebra < 25, "seed " + seed + ": last Algebra video at " + lastAlgebra);
            assertTrue(pulled <= 5);
            // in every run of 8 cards at most 2 were pulled up
            for (int start = 0; start + 8 <= feed.size(); start++) {
                long inWindow = feed.subList(start, start + 8).stream().filter(v -> v.boost() != null).count();
                assertTrue(inWindow <= 2, "seed " + seed + " from " + start);
            }
        }
    }

    @Test
    void pagesWithBoostsDontOverlapOrSkip() {
        boostFixture();
        List<FeedBoost> boosts = List.of(towardAlgebra(false));
        List<String> all = inOrder(boosted(boosts, 42, 0, 100));
        List<String> paged = new ArrayList<>();
        for (int offset = 0; offset < 70; offset += 10) {
            boosted(boosts, 42, offset, 10).forEach(v -> paged.add(v.youtubeId()));
        }
        assertEquals(all, paged);
        assertEquals(65, Set.copyOf(paged).size());
    }

    // A one-question quiz under the video and a first answer to it by {@code userId} at the given time.
    private void answered(long userId, String youtubeId, Instant at) {
        TestDatabase.exec("INSERT INTO video_study (youtube_id, summary, questions, model) VALUES (?, 'Text.', CAST(? AS jsonb), 'test')",
                youtubeId, "[{\"question\":\"Q?\",\"options\":[\"a\",\"b\",\"c\",\"d\"],\"answerIndex\":0,\"explanation\":\"E.\"}]");
        TestDatabase.exec("INSERT INTO quiz_attempts (user_id, youtube_id, question_index, choice, correct, points, answered_at) "
                + "VALUES (?, ?, 0, 0, true, 10, ?)", userId, youtubeId, at.atOffset(ZoneOffset.UTC));
    }

    // Every video that was pulled up over 20 seeds.
    private Set<String> pulledOverSeeds(FeedBoost boost) {
        Set<String> pulled = new HashSet<>();
        for (long seed = 1; seed <= 20; seed++) {
            boosted(List.of(boost), seed, 0, 100).stream().filter(v -> v.boost() != null)
                    .forEach(v -> pulled.add(v.youtubeId()));
        }
        return pulled;
    }

    @Test
    void anUnansweredOnlyBoostSkipsVideosAnsweredBeforeAsOf() {
        boostFixture();
        answered(user, "alge0000001", AS_OF.minusSeconds(3600));
        // answered after the feed started: it still counts as unanswered, so the pages don't move
        answered(user, "alge0000002", AS_OF.plusSeconds(60));
        Set<String> pulled = pulledOverSeeds(towardAlgebra(true));
        assertFalse(pulled.contains("alge0000001"));
        assertTrue(pulled.contains("alge0000002"));
    }

    @Test
    void anotherUsersAnswersDontStopABoost() {
        boostFixture();
        answered(other, "alge0000001", AS_OF.minusSeconds(7200));
        assertTrue(pulledOverSeeds(towardAlgebra(true)).contains("alge0000001"));
    }

    @Test
    void aDislikedVideoStaysOutEvenWhenItsTopicIsBoosted() {
        boostFixture();
        videos.saveFeedback(user, "alge0000003", "disliked");
        List<String> feed = inOrder(boosted(List.of(towardAlgebra(false)), 3, 0, 100));
        assertEquals(64, feed.size());
        assertFalse(feed.contains("alge0000003"));
    }

    @Test
    void aBoostOnlyReachesTopicsInTheFeed() {
        boostFixture();
        // Space isn't part of a Math feed, so its boost changes nothing
        assertEquals(inOrder(boosted(List.of(), 9, 0, 100)),
                inOrder(boosted(List.of(new FeedBoost(space, "Practice: Space", false, 1)), 9, 0, 100)));
    }
}
