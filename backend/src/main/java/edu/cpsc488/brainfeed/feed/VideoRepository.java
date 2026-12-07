package edu.cpsc488.brainfeed.feed;

import edu.cpsc488.brainfeed.ApiException;
import edu.cpsc488.brainfeed.db.Database;

import javax.sql.DataSource;
import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Reads and writes the {@code videos} and per-user video feedback tables. */
public class VideoRepository {

    private final DataSource dataSource;

    /** Wired up in App. */
    public VideoRepository(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    /**
     * Saves videos from a YouTube search, and videos an admin banned are skipped, so a refresh can
     * never bring them back. Videos we already have keep their topic and title; only a missing
     * length is filled in, so videos saved before we looked lengths up get one at the next refresh.
     */
    void saveAll(List<Video> videos) {
        String sql = """
                INSERT INTO videos (youtube_id, topic_id, title, channel_title, published_at, duration_seconds)
                SELECT ?, ?, ?, ?, ?, ?
                WHERE NOT EXISTS (SELECT 1 FROM banned_videos WHERE youtube_id = ?)
                ON CONFLICT (youtube_id) DO UPDATE SET duration_seconds = EXCLUDED.duration_seconds
                    WHERE videos.duration_seconds IS NULL AND EXCLUDED.duration_seconds IS NOT NULL
                """;
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            for (Video v : videos) {
                ps.setString(1, v.youtubeId());
                ps.setInt(2, v.topicId());
                ps.setString(3, v.title());
                ps.setString(4, v.channelTitle());
                ps.setObject(5, v.publishedAt());
                ps.setObject(6, v.durationSeconds(), java.sql.Types.INTEGER);
                ps.setString(7, v.youtubeId());
                ps.addBatch();
            }
            ps.executeBatch();
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * One page of the feed for the given topics, in a shuffled order, with no thumbs applied. The
     * same {@code seed} always gives the same order, so the frontend keeps its seed while scrolling
     * and pages never repeat or skip videos. A new seed (e.g. on page reload) gives a new order.
     *
     * <p>A topic's id also brings in everything under it, two levels down: picking Math includes
     * Algebra 2, and picking Cybersecurity includes a typed CISSP under Security Certifications.
     * The schema never nests deeper than that.
     *
     * <p>This one is for guests (no votes), so it only reads listed topics: a typed topic still
     * waiting for its AI review never reaches a guest's feed, even under a subject they picked.
     *
     * <p>The shuffle hashes every matching video on every page, so the hash has to be cheap:
     * hashtextextended (Postgres's own seeded hash) is about 10 times faster than md5, which made
     * a 20,000-video feed page take 30 ms instead of 9.
     */
    public List<Video> page(Collection<Integer> topicIds, long seed, int offset, int limit) {
        String sql = """
                SELECT youtube_id, title, channel_title, topic_id, published_at, duration_seconds FROM videos
                WHERE topic_id IN (SELECT t.id FROM topics t LEFT JOIN topics p ON p.id = t.parent_id
                                   WHERE (t.id = ANY (?) OR t.parent_id = ANY (?) OR p.parent_id = ANY (?))
                                     AND t.listed)
                ORDER BY hashtextextended(youtube_id, ?) DESC, youtube_id
                LIMIT ? OFFSET ?
                """;
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            Array ids = conn.createArrayOf("integer", topicIds.toArray());
            ps.setArray(1, ids);
            ps.setArray(2, ids);
            ps.setArray(3, ids);
            ps.setLong(4, seed);
            ps.setInt(5, limit);
            ps.setInt(6, offset);
            return readVideos(ps);
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * How hard a disliked channel is pushed down. Its videos get weight 1 / (1 + 3 x net dislikes).
     * Against a normal video (weight 1) a video of weight w comes first w / (1 + w) of the time, so
     * after one dislike that's 1 time in 5 instead of 1 in 2 (in a feed that was half that channel,
     * it gets about 2 of the first 10 instead of 5), and after two dislikes 1 in 8.
     */
    static final int CHANNEL_PENALTY = 3;
    /** Past this many net dislikes a channel is already near the bottom, so stop counting. */
    static final int MAX_CHANNEL_DISLIKES = 10;

    /**
     * Like {@link #page(Collection, long, int, int)}, shaped by thumbs: videos the viewer disliked
     * are left out, and other videos from a channel they disliked come up less often. A liked video
     * from that channel cancels one dislike, so someone who disliked one video from a channel they
     * otherwise like isn't punished for it.
     *
     * <p>"Less often" is a weighted shuffle (Efraimidis and Spirakis): each video's random number u
     * comes from the same seeded hash as the plain feed, and the sort key is ln(u) / weight,
     * highest first. A weight of 1 gives the plain feed's order. The key only depends on the seed
     * and the votes, so paging is stable until the viewer votes again; a vote reorders everything,
     * so the frontend then starts again from page 0 and skips videos it already showed.
     *
     * <p>A guest with no votes gets the plain query, which skips the vote lookups. Typed topics
     * still waiting for their AI review only count for a signed-in viewer who follows them
     * ({@link TopicRepository#VISIBLE_TO_VIEWER}), so picking a subject never brings in someone
     * else's unreviewed topic.
     *
     * <p>Channels are matched by name, since that's what we store. Two channels with the same name
     * would share a penalty; that only affects the voter's own feed.
     */
    public List<Video> page(Collection<Integer> topicIds, FeedVotes votes, long seed, int offset, int limit) {
        if (votes.userId() == null && votes.guestDisliked().isEmpty() && votes.guestLiked().isEmpty()) {
            return page(topicIds, seed, offset, limit);
        }
        // u = hash / 2^64 + 0.5 lands in [0, 1] (float rounding can reach both ends). GREATEST keeps
        // ln() away from 0, which would throw, and ln(u) only goes up with the hash, so weight 1
        // sorts like the plain query's "hash DESC". Each vote's channel is looked up in a subquery,
        // so it's one primary-key lookup per vote instead of a scan of every video (a vote for a
        // video we don't have gets a NULL channel, which matches nothing). The disliked videos are
        // left out with NOT IN, which Postgres checks with one hash table; NOT EXISTS against the
        // votes CTE became a loop over every vote for every video (180 ms instead of 5 for 20,000
        // videos and 200 votes). Video ids are never NULL, so NOT IN means what it says.
        String sql = """
                WITH votes AS (
                    SELECT youtube_id, feedback FROM user_video_feedback WHERE user_id = ?
                    UNION ALL
                    SELECT id, 'disliked' FROM unnest(?::text[]) AS id
                    UNION ALL
                    SELECT id, 'liked' FROM unnest(?::text[]) AS id
                ),
                channel_dislikes AS (
                    SELECT channel_title,
                           LEAST(GREATEST(count(*) FILTER (WHERE feedback = 'disliked')
                                          - count(*) FILTER (WHERE feedback = 'liked'), 0), ?) AS net
                    FROM (SELECT f.feedback,
                                 (SELECT v.channel_title FROM videos v WHERE v.youtube_id = f.youtube_id) AS channel_title
                          FROM votes f) AS voted
                    GROUP BY channel_title
                )
                SELECT v.youtube_id, v.title, v.channel_title, v.topic_id, v.published_at, v.duration_seconds
                FROM videos v
                LEFT JOIN channel_dislikes c ON c.channel_title = v.channel_title
                WHERE v.topic_id IN (SELECT t.id FROM topics t LEFT JOIN topics p ON p.id = t.parent_id
                                     WHERE (t.id = ANY (?) OR t.parent_id = ANY (?) OR p.parent_id = ANY (?))
                                       AND %s)
                  AND v.youtube_id NOT IN (SELECT youtube_id FROM votes WHERE feedback = 'disliked')
                ORDER BY ln(GREATEST(hashtextextended(v.youtube_id, ?)::float8 / 18446744073709551616.0 + 0.5, 1e-18))
                         * (1 + ? * COALESCE(c.net, 0)) DESC,
                         v.youtube_id
                LIMIT ? OFFSET ?
                """.formatted(TopicRepository.VISIBLE_TO_VIEWER);
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            Array ids = conn.createArrayOf("integer", topicIds.toArray());
            ps.setObject(1, votes.userId(), java.sql.Types.BIGINT);
            ps.setArray(2, conn.createArrayOf("text", votes.guestDisliked().toArray()));
            ps.setArray(3, conn.createArrayOf("text", votes.guestLiked().toArray()));
            ps.setInt(4, MAX_CHANNEL_DISLIKES);
            ps.setArray(5, ids);
            ps.setArray(6, ids);
            ps.setArray(7, ids);
            ps.setObject(8, votes.userId(), java.sql.Types.BIGINT);
            ps.setLong(9, seed);
            ps.setInt(10, CHANNEL_PENALTY);
            ps.setInt(11, limit);
            ps.setInt(12, offset);
            return readVideos(ps);
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * At most about one video in this many is brought forward by a boost: the n-th boosted video
     * (counting from 0) is placed no later than just before slot {@code BOOST_EVERY * n + 3} of the
     * plain order. With 4 that's about the 4th, 8th, 12th... card, so at least three of every four
     * cards stay the plain shuffle.
     */
    static final int BOOST_EVERY = 4;

    /**
     * Like {@link #page(Collection, FeedVotes, long, int, int)} for a signed-in viewer, with some
     * videos from the topics in {@code boosts} brought forward ("Mastery in the feed" in
     * docs/api.md). Without boosts, or for a guest, it's exactly that query.
     *
     * <p>Every video first gets its place in the thumbs-weighted shuffle ({@code plain_rank}). The
     * boosted ones are also shuffled among themselves with their boost's weight ({@code boost_rank},
     * ln(u) / weight like the thumbs). The n-th of those moves up to just before slot
     * {@code BOOST_EVERY * n + 3} if it was further down, and only those get the {@code boost}
     * label; one that was already that high stays where it was, without one. So the feed is still
     * the shuffle, with at most about one card in four pulled up.
     *
     * <p>Both orders depend only on the seed, the votes and {@code asOf}: which videos count as
     * answered is read as of then (quiz answers keep their time), and so are the boosts
     * (MasteryRepository.feedBoosts). Answering quizzes while scrolling therefore doesn't move
     * anything between pages. Watch history isn't used for "answered": it's rewritten on every
     * replay and can be cleared, which would move pages.
     */
    public List<Video> page(Collection<Integer> topicIds, FeedVotes votes, List<FeedBoost> boosts, Instant asOf,
                            long seed, int offset, int limit) {
        if (votes.userId() == null || boosts.isEmpty()) {
            return page(topicIds, votes, seed, offset, limit);
        }
        // The CTEs and the shuffle key are the votes query above (a signed-in viewer has no guest
        // lists). The boosts come in as three arrays, one entry per topic (FeedBoosts never repeats
        // a topic, so the join can't double a video). Only the id, key and weight go through the
        // ranking, the boosted videos are ranked on their own, and the viewer's answered videos
        // are one hash table; titles are joined back for the page alone. Ranking whole rows, with
        // one quiz_attempts lookup per video, took 46 ms on 20,000 videos instead of about 15.
        String sql = """
                WITH votes AS (
                    SELECT youtube_id, feedback FROM user_video_feedback WHERE user_id = ?
                ),
                channel_dislikes AS (
                    SELECT channel_title,
                           LEAST(GREATEST(count(*) FILTER (WHERE feedback = 'disliked')
                                          - count(*) FILTER (WHERE feedback = 'liked'), 0), ?) AS net
                    FROM (SELECT f.feedback,
                                 (SELECT v.channel_title FROM videos v WHERE v.youtube_id = f.youtube_id) AS channel_title
                          FROM votes f) AS voted
                    GROUP BY channel_title
                ),
                boosts AS (
                    SELECT * FROM unnest(?::int[], ?::boolean[], ?::int[]) AS b(topic_id, unanswered_only, weight)
                ),
                answered AS (
                    SELECT DISTINCT youtube_id FROM quiz_attempts WHERE user_id = ? AND answered_at <= ?
                ),
                keyed AS (
                    SELECT v.youtube_id,
                           ln(GREATEST(hashtextextended(v.youtube_id, ?)::float8 / 18446744073709551616.0 + 0.5, 1e-18))
                               * (1 + ? * COALESCE(c.net, 0)) AS key,
                           CASE WHEN NOT b.unanswered_only OR a.youtube_id IS NULL THEN b.weight END AS weight
                    FROM videos v
                    LEFT JOIN channel_dislikes c ON c.channel_title = v.channel_title
                    LEFT JOIN boosts b ON b.topic_id = v.topic_id
                    LEFT JOIN answered a ON a.youtube_id = v.youtube_id
                    WHERE v.topic_id IN (SELECT t.id FROM topics t LEFT JOIN topics p ON p.id = t.parent_id
                                         WHERE (t.id = ANY (?) OR t.parent_id = ANY (?) OR p.parent_id = ANY (?))
                                           AND %s)
                      AND v.youtube_id NOT IN (SELECT youtube_id FROM votes WHERE feedback = 'disliked')
                ),
                boosted AS (
                    SELECT youtube_id, row_number() OVER (ORDER BY key / weight DESC, youtube_id) - 1 AS boost_rank
                    FROM keyed WHERE weight IS NOT NULL
                ),
                placed AS (
                    SELECT k.youtube_id, row_number() OVER (ORDER BY k.key DESC, k.youtube_id) - 1 AS plain_rank,
                           b.boost_rank
                    FROM keyed k LEFT JOIN boosted b ON b.youtube_id = k.youtube_id
                ),
                slotted AS (
                    SELECT youtube_id, (boost_rank IS NOT NULL AND ? * boost_rank + 2.5 < plain_rank) AS pulled,
                           boost_rank, plain_rank
                    FROM placed
                ),
                picked AS (
                    SELECT youtube_id, pulled, CASE WHEN pulled THEN ? * boost_rank + 2.5 ELSE plain_rank END AS slot
                    FROM slotted
                    ORDER BY slot, youtube_id
                    LIMIT ? OFFSET ?
                )
                SELECT v.youtube_id, v.title, v.channel_title, v.topic_id, v.published_at, v.duration_seconds, p.pulled
                FROM picked p JOIN videos v ON v.youtube_id = p.youtube_id
                ORDER BY p.slot, p.youtube_id
                """.formatted(TopicRepository.VISIBLE_TO_VIEWER);
        Map<Integer, String> labels = new HashMap<>();
        boosts.forEach(b -> labels.put(b.topicId(), b.label()));
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            Array ids = conn.createArrayOf("integer", topicIds.toArray());
            int i = 1;
            ps.setLong(i++, votes.userId());
            ps.setInt(i++, MAX_CHANNEL_DISLIKES);
            ps.setArray(i++, conn.createArrayOf("integer", boosts.stream().map(FeedBoost::topicId).toArray()));
            ps.setArray(i++, conn.createArrayOf("boolean", boosts.stream().map(FeedBoost::unansweredOnly).toArray()));
            ps.setArray(i++, conn.createArrayOf("integer", boosts.stream().map(FeedBoost::weight).toArray()));
            ps.setLong(i++, votes.userId());
            ps.setObject(i++, asOf.atOffset(ZoneOffset.UTC));
            ps.setLong(i++, seed);
            ps.setInt(i++, CHANNEL_PENALTY);
            ps.setArray(i++, ids);
            ps.setArray(i++, ids);
            ps.setArray(i++, ids);
            ps.setLong(i++, votes.userId());
            ps.setInt(i++, BOOST_EVERY);
            ps.setInt(i++, BOOST_EVERY);
            ps.setInt(i++, limit);
            ps.setInt(i, offset);
            List<Video> videos = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Video video = readVideo(rs);
                    videos.add(rs.getBoolean("pulled") ? video.withBoost(labels.get(video.topicId())) : video);
                }
            }
            return videos;
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    /** Runs a feed query and reads its rows into videos, in order. */
    private static List<Video> readVideos(PreparedStatement ps) throws SQLException {
        List<Video> videos = new ArrayList<>();
        try (ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                videos.add(readVideo(rs));
            }
        }
        return videos;
    }

    private static Video readVideo(ResultSet rs) throws SQLException {
        return new Video(
                rs.getString("youtube_id"),
                rs.getString("title"),
                rs.getString("channel_title"),
                rs.getInt("topic_id"),
                rs.getObject("published_at", OffsetDateTime.class),
                rs.getObject("duration_seconds", Integer.class));
    }

    /**
     * Most likes and dislikes one account can keep. Every feed page reads all of the viewer's
     * votes, so without a cap one account could vote on every video and make each of its own feed
     * pages slow. Measured on 40,000 videos: a page took 11 ms with 50 votes, 17 ms with 1,000 and
     * 144 ms with a vote on every video. Guests' browsers keep 50 of each.
     */
    static final int MAX_VOTES = 1000;

    /**
     * Saves a user's like or dislike. Changing an existing vote always works; a new one only while
     * the user has fewer than {@link #MAX_VOTES}. Returns false if the video isn't in the database.
     *
     * @throws ApiException 409 if the user already has {@link #MAX_VOTES} votes
     */
    public boolean saveFeedback(long userId, String youtubeId, String feedback) {
        String sql = """
                INSERT INTO user_video_feedback (user_id, youtube_id, feedback)
                SELECT ?, youtube_id, ? FROM videos
                WHERE youtube_id = ?
                  AND (EXISTS (SELECT 1 FROM user_video_feedback WHERE user_id = ? AND youtube_id = ?)
                       OR (SELECT count(*) FROM user_video_feedback WHERE user_id = ?) < ?)
                ON CONFLICT (user_id, youtube_id) DO UPDATE SET feedback = EXCLUDED.feedback
                """;
        // Locking the user's row makes two votes at once take turns, so they can't both see 999
        // and both insert (see Database.inTransaction).
        return Database.inTransaction(dataSource, conn -> {
            try (PreparedStatement lock = conn.prepareStatement("SELECT 1 FROM users WHERE id = ? FOR NO KEY UPDATE")) {
                lock.setLong(1, userId);
                lock.executeQuery().close();
            }
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setLong(1, userId);
                ps.setString(2, feedback);
                ps.setString(3, youtubeId);
                ps.setLong(4, userId);
                ps.setString(5, youtubeId);
                ps.setLong(6, userId);
                ps.setInt(7, MAX_VOTES);
                if (ps.executeUpdate() > 0) {
                    return true;
                }
            }
            try (PreparedStatement ps = conn.prepareStatement("SELECT 1 FROM videos WHERE youtube_id = ?")) {
                ps.setString(1, youtubeId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        return false;
                    }
                }
            }
            throw ApiException.conflict("You can have at most " + MAX_VOTES
                    + " likes and dislikes. Clear some in Your videos first.");
        });
    }

    /** Clears a user's like or dislike. Clearing one that isn't there does nothing. */
    public void clearFeedback(long userId, String youtubeId) {
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "DELETE FROM user_video_feedback WHERE user_id = ? AND youtube_id = ?")) {
            ps.setLong(1, userId);
            ps.setString(2, youtubeId);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    /** Returns only this user's videos for the selected feedback value. */
    public List<SavedVideo> findFeedback(long userId, String feedback) {
        String sql = """
                SELECT v.youtube_id, v.title, v.channel_title
                FROM user_video_feedback f
                JOIN videos v ON v.youtube_id = f.youtube_id
                WHERE f.user_id = ? AND f.feedback = ?
                ORDER BY lower(v.title), v.youtube_id
                """;
        List<SavedVideo> savedVideos = new ArrayList<>();
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            ps.setString(2, feedback);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    savedVideos.add(new SavedVideo(
                            rs.getString("youtube_id"),
                            rs.getString("title"),
                            rs.getString("channel_title")));
                }
            }
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
        return savedVideos;
    }
}
