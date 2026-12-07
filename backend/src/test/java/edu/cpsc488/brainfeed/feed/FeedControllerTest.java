package edu.cpsc488.brainfeed.feed;

import edu.cpsc488.brainfeed.ApiException;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// Tests the input checks and paging in FeedController, without a database. The endpoints are
// tested over real HTTP in FeedApiTest.
class FeedControllerTest {

    private static final Set<Integer> REAL_TOPICS = Set.of(1, 2, 3);

    private static void assertBadRequest(Runnable code) {
        ApiException e = assertThrows(ApiException.class, code::run);
        assertEquals(400, e.status());
    }

    private static List<Video> fakeVideos(int count) {
        List<Video> videos = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            videos.add(new Video("video%06d".formatted(i).substring(0, 11), "Video " + i, "Test Channel", 1, OffsetDateTime.now()));
        }
        return videos;
    }

    @Test
    void readsANormalFeedRequest() {
        FeedController.FeedQuery query = FeedController.parseFeedQuery("1, 2,3", "42", "2");
        assertEquals(List.of(1, 2, 3), query.topicIds());
        assertEquals(42, query.seed());
        assertEquals(2, query.page());
    }

    @Test
    void seedAndPageDefaultToZero() {
        FeedController.FeedQuery query = FeedController.parseFeedQuery("1", null, "");
        assertEquals(0, query.seed());
        assertEquals(0, query.page());
    }

    @Test
    void theLengthFilterDefaultsToAny() {
        assertEquals(VideoLength.ANY, FeedController.parseFeedQuery("1", null, null).length());
        assertEquals(VideoLength.ANY, FeedController.parseFeedQuery("1", null, null, "").length());
        assertEquals(VideoLength.ANY, FeedController.parseFeedQuery("1", null, null, "any").length());
        assertEquals(VideoLength.SHORT, FeedController.parseFeedQuery("1", null, null, "short").length());
        assertEquals(VideoLength.LONG, FeedController.parseFeedQuery("1", null, null, "long").length());
    }

    @Test
    void onlyTheThreeLengthsAreAccepted() {
        for (String bad : List.of("SHORT", "shorts", " short", "short ", "medium", "1", "short,long", "'; DROP TABLE videos--")) {
            ApiException e = assertThrows(ApiException.class, () -> FeedController.parseFeedQuery("1", null, null, bad));
            assertEquals(400, e.status());
            assertEquals(VideoLength.INVALID, e.getMessage());
        }
    }

    @Test
    void theVideoFromThePreviousPageIsDroppedAndTheLookaheadKept() {
        List<Video> found = fakeVideos(FeedController.PAGE_SIZE + 2);
        List<Video> page = FeedController.withVariety(found, true);
        assertEquals(FeedController.PAGE_SIZE + 1, page.size());
        assertTrue(!page.contains(found.get(0)));
        assertEquals(found.get(FeedController.PAGE_SIZE + 1), page.get(FeedController.PAGE_SIZE));
        // page 0 has no previous video; all from one channel and topic, so nothing moves either
        List<Video> first = found.subList(0, FeedController.PAGE_SIZE + 1);
        assertEquals(first, FeedController.withVariety(first, false));
    }

    @Test
    void missingTopicsIsRejected() {
        assertBadRequest(() -> FeedController.parseFeedQuery(null, null, null));
        assertBadRequest(() -> FeedController.parseFeedQuery(" ", null, null));
    }

    @Test
    void topicsThatArentNumbersAreRejected() {
        assertBadRequest(() -> FeedController.parseFeedQuery("1,abc", null, null));
        assertBadRequest(() -> FeedController.parseFeedQuery("1,", null, null));
        assertBadRequest(() -> FeedController.parseFeedQuery("1' OR 1=1--", null, null));
    }

    @Test
    void badSeedOrPageIsRejected() {
        assertBadRequest(() -> FeedController.parseFeedQuery("1", "abc", null));
        assertBadRequest(() -> FeedController.parseFeedQuery("1", null, "-1"));
        assertBadRequest(() -> FeedController.parseFeedQuery("1", null, String.valueOf(FeedController.MAX_PAGE + 1)));
    }

    @Test
    void tooManyTopicsIsRejected() {
        String[] ids = new String[FeedController.MAX_TOPICS_PER_REQUEST + 1];
        Arrays.fill(ids, "1");
        assertBadRequest(() -> FeedController.parseFeedQuery(String.join(",", ids), null, null));
    }

    @Test
    void savingTooManyInterestsIsRejectedToo() {
        // the same cap as the feed, checked before anything else so a huge list is cheap to refuse
        List<Integer> ids = new ArrayList<>();
        for (int i = 0; i <= FeedController.MAX_TOPICS_PER_REQUEST; i++) {
            ids.add(1);
        }
        assertBadRequest(() -> FeedController.checkTopicIds(ids, REAL_TOPICS));
    }

    @Test
    void duplicateTopicsAreRemoved() {
        assertEquals(List.of(2, 1), List.copyOf(FeedController.checkTopicIds(List.of(2, 1, 2), REAL_TOPICS)));
    }

    @Test
    void emptyOrMissingTopicListIsRejected() {
        assertBadRequest(() -> FeedController.checkTopicIds(List.of(), REAL_TOPICS));
        assertBadRequest(() -> FeedController.checkTopicIds(null, REAL_TOPICS));
        assertBadRequest(() -> FeedController.checkTopicIds(Arrays.asList(1, null), REAL_TOPICS));
    }

    @Test
    void topicThatDoesntExistIsRejected() {
        assertBadRequest(() -> FeedController.checkTopicIds(List.of(1, 999), REAL_TOPICS));
    }

    @Test
    void acceptsOnlyYoutubeVideoIdsForFeedback() {
        assertEquals("dQw4w9WgXcQ", FeedController.checkYoutubeId("dQw4w9WgXcQ"));
        assertBadRequest(() -> FeedController.checkYoutubeId("short"));
        assertBadRequest(() -> FeedController.checkYoutubeId("dQw4w9WgXc!"));
        assertBadRequest(() -> FeedController.checkYoutubeId("dQw4w9WgXcQQ"));
        assertBadRequest(() -> FeedController.checkYoutubeId("../../users"));
        assertBadRequest(() -> FeedController.checkYoutubeId(null));
    }

    @Test
    void acceptsOnlyLikedOrDislikedFeedback() {
        assertEquals("liked", FeedController.checkFeedback("liked"));
        assertEquals("disliked", FeedController.checkFeedback("disliked"));
        assertBadRequest(() -> FeedController.checkFeedback("other"));
        assertBadRequest(() -> FeedController.checkFeedback(null));
    }

    @Test
    void fullPageHasANextPage() {
        // the database gets asked for 11 so we know there's more
        FeedController.FeedPage page = FeedController.toPage(fakeVideos(FeedController.PAGE_SIZE + 1), 0, false);
        assertEquals(FeedController.PAGE_SIZE, page.videos().size());
        assertEquals(1, page.nextPage());
    }

    @Test
    void lastPageHasNoNextPage() {
        FeedController.FeedPage page = FeedController.toPage(fakeVideos(5), 3, false);
        assertEquals(5, page.videos().size());
        assertNull(page.nextPage());
    }

    @Test
    void exactlyOnePageLeftHasNoNextPage() {
        assertNull(FeedController.toPage(fakeVideos(FeedController.PAGE_SIZE), 0, false).nextPage());
    }

    @Test
    void noNextPageAfterTheMaxPage() {
        assertNull(FeedController.toPage(fakeVideos(FeedController.PAGE_SIZE + 1), FeedController.MAX_PAGE, false).nextPage());
    }

    @Test
    void emptyPageSaysWhenVideosAreStillBeingFetched() {
        // the frontend uses this to show "finding videos" instead of "no videos"
        FeedController.FeedPage page = FeedController.toPage(fakeVideos(0), 0, true);
        assertTrue(page.videos().isEmpty());
        assertTrue(page.fetching());
    }

    @Test
    void aSignedInUsersVoteParametersAreIgnored() {
        assertEquals(FeedVotes.ofUser(5L), FeedController.feedVotes(5L, "video000001", "not an id at all"));
    }

    @Test
    void aGuestsVotesAreRead() {
        FeedVotes votes = FeedController.feedVotes(null, "video000001,video000002,video000001", "video000003");
        assertNull(votes.userId());
        assertEquals(Set.of("video000001", "video000002"), votes.guestDisliked());
        assertEquals(Set.of("video000003"), votes.guestLiked());
        assertEquals(FeedVotes.NONE, FeedController.feedVotes(null, null, ""));
    }

    @Test
    void badGuestVotesAreRejected() {
        assertBadRequest(() -> FeedController.parseVideoIds("video000001,"));
        assertBadRequest(() -> FeedController.parseVideoIds("video000001, video000002"));
        assertBadRequest(() -> FeedController.parseVideoIds("'; DROP TABLE"));
        assertBadRequest(() -> FeedController.parseVideoIds("video0000012"));
    }

    @Test
    void guestVotesAreCapped() {
        String fifty = String.join(",", Collections.nCopies(FeedController.MAX_GUEST_VOTES, "video000001"));
        assertEquals(Set.of("video000001"), FeedController.parseVideoIds(fifty));
        assertBadRequest(() -> FeedController.parseVideoIds(fifty + ",video000002"));
        assertBadRequest(() -> FeedController.parseVideoIds("video000001,".repeat(10_000)));
    }

    @Test
    void asOfIsNowOnTheFirstPageAndWhatWasSentAfter() {
        Instant now = Instant.parse("2026-12-06T12:00:00.123456Z");
        // cut to milliseconds, so the value the page returns comes back exactly
        assertEquals(Instant.parse("2026-12-06T12:00:00.123Z"), FeedController.asOf(null, now));
        assertEquals(Instant.parse("2026-12-06T12:00:00.123Z"), FeedController.asOf("", now));
        Instant tenMinutesAgo = now.minus(Duration.ofMinutes(10));
        assertEquals(Instant.ofEpochMilli(tenMinutesAgo.toEpochMilli()),
                FeedController.asOf(String.valueOf(tenMinutesAgo.toEpochMilli()), now));
    }

    @Test
    void anAsOfFromTheFutureOrOverADayAgoIsReplacedWithNow() {
        Instant now = Instant.parse("2026-12-06T12:00:00Z");
        String tomorrow = String.valueOf(now.plus(Duration.ofDays(1)).toEpochMilli());
        String lastWeek = String.valueOf(now.minus(Duration.ofDays(7)).toEpochMilli());
        assertEquals(now, FeedController.asOf(tomorrow, now));
        assertEquals(now, FeedController.asOf(lastWeek, now));
        assertEquals(now, FeedController.asOf("-5", now));
        assertEquals(now, FeedController.asOf(String.valueOf(Long.MAX_VALUE), now));
    }

    @Test
    void anAsOfThatIsntAWholeNumberIsRejected() {
        Instant now = Instant.parse("2026-12-06T12:00:00Z");
        assertBadRequest(() -> FeedController.asOf("yesterday", now));
        assertBadRequest(() -> FeedController.asOf("1.5", now));
        assertBadRequest(() -> FeedController.asOf("99999999999999999999", now));
    }

    @Test
    void aPageCarriesItsAsOfAndAGuestsDoesnt() {
        Instant asOf = Instant.parse("2026-12-06T12:00:00Z");
        assertEquals(asOf.toEpochMilli(), FeedController.toPage(fakeVideos(3), 0, false, asOf).asOf());
        assertNull(FeedController.toPage(fakeVideos(3), 0, false).asOf());
    }
}
