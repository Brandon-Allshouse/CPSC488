package edu.cpsc488.brainfeed.feed;

import edu.cpsc488.brainfeed.ApiException;
import edu.cpsc488.brainfeed.db.Database;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Reads and writes the {@code playlists} and {@code playlist_videos} tables (see
 * R__schema.sql). Every query includes the user's id, so one user can never see or change
 * another user's playlists, even with a guessed playlist id.
 */
public class PlaylistRepository {

    static final String WATCH_LATER = "Watch later";
    // Plenty for a person, and stops one account from filling the database. Counts the user's own
    // playlists, not Watch later.
    static final int MAX_PLAYLISTS = 50;
    static final int MAX_VIDEOS_PER_PLAYLIST = 500;

    private static final String UNIQUE_VIOLATION = "23505";

    private final DataSource dataSource;

    /** Wired up in App. */
    public PlaylistRepository(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    /**
     * All of the user's playlists with their videos: Watch later first, then by name, each one's
     * videos newest first.
     *
     * <p>The playlists are put in order first (there are at most 51), so the big sort over every
     * video only compares numbers and times. Sorting all rows by lower(name) compared text with
     * the database's collation on every row: for a full account (50 playlists of 500 videos) the
     * query took 88 ms that way and 68 ms this way.
     */
    public List<Playlist> list(long userId) {
        ensureWatchLater(userId);
        String sql = """
                WITH p AS (
                    SELECT id, name, watch_later,
                           row_number() OVER (ORDER BY watch_later DESC, lower(name), id) AS position
                    FROM playlists WHERE user_id = ?
                )
                SELECT p.id, p.name, p.watch_later, v.youtube_id, v.title, v.channel_title
                FROM p
                LEFT JOIN playlist_videos pv ON pv.playlist_id = p.id
                LEFT JOIN videos v ON v.youtube_id = pv.youtube_id
                ORDER BY p.position, pv.added_at DESC, pv.youtube_id
                """;
        Map<Long, Playlist> playlists = new LinkedHashMap<>();
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                // One row per video (an empty playlist gets one row with no video), already in display order,
                // so the rows are grouped into playlists as they come.
                while (rs.next()) {
                    long id = rs.getLong("id");
                    Playlist playlist = playlists.get(id);
                    if (playlist == null) {
                        playlist = new Playlist(id, rs.getString("name"), rs.getBoolean("watch_later"), new ArrayList<>());
                        playlists.put(id, playlist);
                    }
                    String youtubeId = rs.getString("youtube_id");
                    if (youtubeId != null) {
                        playlist.videos().add(new SavedVideo(youtubeId, rs.getString("title"), rs.getString("channel_title")));
                    }
                }
            }
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
        return List.copyOf(playlists.values());
    }

    /**
     * Creates an empty playlist. {@code name} must already be checked (PlaylistController.checkName).
     *
     * @throws ApiException 409 if the user already has a playlist with that name, or has too many
     */
    public Playlist create(long userId, String name) {
        if (WATCH_LATER.equalsIgnoreCase(name)) {
            throw ApiException.conflict("You already have a playlist with that name.");
        }
        // The user's row is locked first, so two creates at once take turns and can't both get past
        // the limit (see Database.inTransaction). Watch later doesn't count: the limit is on the
        // user's own playlists.
        String sql = """
                INSERT INTO playlists (user_id, name)
                SELECT ?, ?
                WHERE (SELECT count(*) FROM playlists WHERE user_id = ? AND NOT watch_later) < ?
                RETURNING id
                """;
        try {
            return Database.inTransaction(dataSource, conn -> {
                lock(conn, "SELECT 1 FROM users WHERE id = ? FOR NO KEY UPDATE", userId, null);
                try (PreparedStatement ps = conn.prepareStatement(sql)) {
                    ps.setLong(1, userId);
                    ps.setString(2, name);
                    ps.setLong(3, userId);
                    ps.setInt(4, MAX_PLAYLISTS);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw ApiException.conflict("You can have at most " + MAX_PLAYLISTS + " playlists.");
                        }
                        return new Playlist(rs.getLong("id"), name, false, new ArrayList<>());
                    }
                }
            });
        } catch (RuntimeException e) {
            // inTransaction wraps SQL errors; a duplicate name is the one we expect.
            if (e.getCause() instanceof SQLException cause && UNIQUE_VIOLATION.equals(cause.getSQLState())) {
                throw ApiException.conflict("You already have a playlist with that name.");
            }
            throw e;
        }
    }

    /** Deletes one of the user's playlists. Returns false if it isn't theirs or is Watch later. */
    public boolean delete(long userId, long playlistId) {
        String sql = "DELETE FROM playlists WHERE id = ? AND user_id = ? AND NOT watch_later";
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, playlistId);
            ps.setLong(2, userId);
            return ps.executeUpdate() > 0;
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * Adds a video to one of the user's playlists. Adding a video that's already there does nothing.
     *
     * @throws ApiException 404 if the playlist isn't theirs, 400 if the video isn't in our database,
     *                      409 if the playlist is full
     */
    public void addVideo(long userId, long playlistId, String youtubeId) {
        String sql = """
                INSERT INTO playlist_videos (playlist_id, youtube_id)
                SELECT ?, youtube_id FROM videos
                WHERE youtube_id = ?
                  AND (SELECT count(*) FROM playlist_videos WHERE playlist_id = ?) < ?
                ON CONFLICT (playlist_id, youtube_id) DO NOTHING
                """;
        // Locking the playlist's row checks it's theirs and makes two adds at once take turns, so
        // they can't both see 499 and both insert. A playlist deleted meanwhile is simply not found.
        Database.inTransaction(dataSource, conn -> {
            if (!lock(conn, "SELECT 1 FROM playlists WHERE id = ? AND user_id = ? FOR NO KEY UPDATE", playlistId, userId)) {
                throw ApiException.notFound(PlaylistController.PLAYLIST_NOT_FOUND);
            }
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setLong(1, playlistId);
                ps.setString(2, youtubeId);
                ps.setLong(3, playlistId);
                ps.setInt(4, MAX_VIDEOS_PER_PLAYLIST);
                if (ps.executeUpdate() == 0 && !contains(conn, playlistId, youtubeId)) {
                    // Nothing added and it wasn't already there: either the video doesn't exist or the
                    // playlist is full.
                    if (!videoExists(conn, youtubeId)) {
                        throw ApiException.badRequest(FeedController.VIDEO_NOT_FOUND);
                    }
                    throw ApiException.conflict("A playlist can hold at most " + MAX_VIDEOS_PER_PLAYLIST + " videos.");
                }
            }
            return null;
        });
    }

    /** Removes a video from one of the user's playlists. Returns false if the playlist isn't theirs. */
    public boolean removeVideo(long userId, long playlistId, String youtubeId) {
        if (!owns(userId, playlistId)) {
            return false;
        }
        String sql = "DELETE FROM playlist_videos WHERE playlist_id = ? AND youtube_id = ?";
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, playlistId);
            ps.setString(2, youtubeId);
            ps.executeUpdate();
            return true;
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    /** Makes the user's Watch later playlist if they don't have one yet. */
    private void ensureWatchLater(long userId) {
        // The NOT EXISTS skips the insert (and doesn't use up an id) when it's already there; ON
        // CONFLICT covers two requests making it at the same moment.
        String sql = """
                INSERT INTO playlists (user_id, name, watch_later)
                SELECT ?, ?, true
                WHERE NOT EXISTS (SELECT 1 FROM playlists WHERE user_id = ? AND watch_later)
                ON CONFLICT DO NOTHING
                """;
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            ps.setString(2, WATCH_LATER);
            ps.setLong(3, userId);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    /** Whether the playlist exists and belongs to the user. */
    private boolean owns(long userId, long playlistId) {
        String sql = "SELECT 1 FROM playlists WHERE id = ? AND user_id = ?";
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, playlistId);
            ps.setLong(2, userId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * Runs one of the row-locking SELECTs above. Returns false if the row doesn't exist (or isn't
     * the user's). {@code second} is null for the one-placeholder query.
     */
    private static boolean lock(Connection conn, String sql, long first, Long second) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, first);
            if (second != null) {
                ps.setLong(2, second);
            }
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /** Whether the video is already in the playlist. */
    private static boolean contains(Connection conn, long playlistId, String youtubeId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT 1 FROM playlist_videos WHERE playlist_id = ? AND youtube_id = ?")) {
            ps.setLong(1, playlistId);
            ps.setString(2, youtubeId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /** Whether the video is in our videos table. */
    private static boolean videoExists(Connection conn, String youtubeId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("SELECT 1 FROM videos WHERE youtube_id = ?")) {
            ps.setString(1, youtubeId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }
}
