package edu.cpsc488.brainfeed.feed;

import javax.sql.DataSource;
import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/** Reads and writes the {@code videos} and per-user video feedback tables. */
public class VideoRepository {

    private final DataSource dataSource;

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
     * One page of the feed for the given topics, in a shuffled order. The same {@code seed} always
     * gives the same order, so the frontend keeps its seed while scrolling and pages never repeat
     * or skip videos. A new seed (e.g. on page reload) gives a new order.
     *
     * <p>A topic's id also brings in everything under it, two levels down: picking Math includes
     * Algebra 2, and picking Cybersecurity includes a typed CISSP under Security Certifications.
     * The schema never nests deeper than that.
     *
     * <p>The shuffle hashes every matching video on every page, so the hash has to be cheap:
     * hashtextextended (Postgres's own seeded hash) is about 10 times faster than md5, which made
     * a 20,000-video feed page take 30 ms instead of 9.
     */
    public List<Video> page(Collection<Integer> topicIds, long seed, int offset, int limit) {
        String sql = """
                SELECT youtube_id, title, channel_title, topic_id, published_at, duration_seconds FROM videos
                WHERE topic_id IN (SELECT t.id FROM topics t LEFT JOIN topics p ON p.id = t.parent_id
                                   WHERE t.id = ANY (?) OR t.parent_id = ANY (?) OR p.parent_id = ANY (?))
                ORDER BY hashtextextended(youtube_id, ?), youtube_id
                LIMIT ? OFFSET ?
                """;
        List<Video> videos = new ArrayList<>();
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            Array ids = conn.createArrayOf("integer", topicIds.toArray());
            ps.setArray(1, ids);
            ps.setArray(2, ids);
            ps.setArray(3, ids);
            ps.setLong(4, seed);
            ps.setInt(5, limit);
            ps.setInt(6, offset);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    videos.add(new Video(
                            rs.getString("youtube_id"),
                            rs.getString("title"),
                            rs.getString("channel_title"),
                            rs.getInt("topic_id"),
                            rs.getObject("published_at", OffsetDateTime.class),
                            rs.getObject("duration_seconds", Integer.class)));
                }
            }
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
        return videos;
    }

    /** Saves or clears a user's feedback. Returns false if the video isn't in the database. */
    public boolean saveFeedback(long userId, String youtubeId, String feedback) {
        String sql = """
                INSERT INTO user_video_feedback (user_id, youtube_id, feedback)
                SELECT ?, youtube_id, ? FROM videos WHERE youtube_id = ?
                ON CONFLICT (user_id, youtube_id) DO UPDATE SET feedback = EXCLUDED.feedback
                """;
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(feedback == null
                     ? "DELETE FROM user_video_feedback WHERE user_id = ? AND youtube_id = ?"
                     : sql)) {
            ps.setLong(1, userId);
            if (feedback == null) {
                ps.setString(2, youtubeId);
                ps.executeUpdate();
                return true;
            }
            ps.setString(2, feedback);
            ps.setString(3, youtubeId);
            return ps.executeUpdate() > 0;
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
