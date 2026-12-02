package edu.cpsc488.brainfeed.feed;

import edu.cpsc488.brainfeed.db.Database;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Reads and writes the {@code topics} and {@code user_interests} tables. */
public class TopicRepository {

    /** A topic plus the query used to search YouTube for it. Only used by FeedRefresher. */
    record SearchTopic(int id, String searchQuery) {
    }

    private final DataSource dataSource;

    /** Wired up in App. */
    public TopicRepository(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    // A topic this viewer may see: everyone sees listed topics (seeded, or typed and passed by the
    // AI review); a typed topic still waiting, or held for an admin, is only seen by the people who
    // follow it (SECURITY.md gap 17). The viewer's id is bound twice; NULL (a guest) matches no
    // interests. Uses the user_interests primary key, so it's one index lookup per hidden topic.
    static final String VISIBLE_TO_VIEWER = "(t.listed OR EXISTS (SELECT 1 FROM user_interests ui "
            + "WHERE ui.user_id = ? AND ui.topic_id = t.id))";

    /**
     * Subjects first, alphabetically, then sub-subjects in id order (the order they're learned in).
     * Only topics this viewer may see ({@link #VISIBLE_TO_VIEWER}); {@code userId} is null for a guest.
     */
    public List<Topic> listAll(Long userId) {
        String sql = """
                SELECT t.id, t.name, t.parent_id, t.source, t.listed FROM topics t
                WHERE %s
                ORDER BY t.parent_id IS NOT NULL, CASE WHEN t.parent_id IS NULL THEN t.name END, t.id
                """.formatted(VISIBLE_TO_VIEWER);
        List<Topic> topics = new ArrayList<>();
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setObject(1, userId, Types.BIGINT);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    topics.add(new Topic(rs.getInt("id"), rs.getString("name"), rs.getObject("parent_id", Integer.class),
                            "ai".equals(rs.getString("source")), !rs.getBoolean("listed")));
                }
            }
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
        return topics;
    }

    /**
     * The ones among {@code topicIds} that are real topics this viewer may see, so a guessed id
     * can't be used to follow or watch someone else's topic before its review.
     */
    public Set<Integer> existingIds(Collection<Integer> topicIds, Long userId) {
        Set<Integer> found = new HashSet<>();
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "SELECT t.id FROM topics t WHERE t.id = ANY (?) AND " + VISIBLE_TO_VIEWER)) {
            ps.setArray(1, conn.createArrayOf("integer", topicIds.toArray()));
            ps.setObject(2, userId, Types.BIGINT);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    found.add(rs.getInt("id"));
                }
            }
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
        return found;
    }

    /** The topic ids the user picked, or an empty list if they haven't picked any yet. */
    public List<Integer> findInterests(long userId) {
        List<Integer> ids = new ArrayList<>();
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "SELECT topic_id FROM user_interests WHERE user_id = ? ORDER BY topic_id")) {
            ps.setLong(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    ids.add(rs.getInt("topic_id"));
                }
            }
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
        return ids;
    }

    /**
     * Replaces all of the user's interests with {@code topicIds}, in one transaction, so a failure
     * halfway through can't leave them with no interests. Callers must check the ids exist first.
     *
     * <p>The user's row is locked first, so two saves at once (a double click, two tabs) take
     * turns: the second one's delete then sees the first one's rows, instead of both inserting the
     * same ids and one failing with a duplicate key. The last save wins.
     */
    public void replaceInterests(long userId, Collection<Integer> topicIds) {
        Database.inTransaction(dataSource, conn -> {
            try (PreparedStatement lock = conn.prepareStatement("SELECT 1 FROM users WHERE id = ? FOR NO KEY UPDATE");
                 PreparedStatement delete = conn.prepareStatement("DELETE FROM user_interests WHERE user_id = ?");
                 PreparedStatement insert = conn.prepareStatement(
                         "INSERT INTO user_interests (user_id, topic_id) VALUES (?, ?) ON CONFLICT DO NOTHING")) {
                lock.setLong(1, userId);
                lock.executeQuery().close();
                delete.setLong(1, userId);
                delete.executeUpdate();
                for (int topicId : topicIds) {
                    insert.setLong(1, userId);
                    insert.setInt(2, topicId);
                    insert.addBatch();
                }
                insert.executeBatch();
            }
            return null;
        });
    }

    /**
     * Topics that have never been fetched, or not within {@code maxAge}. Topics someone has picked
     * come first, so a new pick gets videos within the hour instead of waiting its turn. AI-made
     * topics nobody has picked are skipped, so a growing catalog can't use up the YouTube quota.
     */
    List<SearchTopic> dueForRefresh(Duration maxAge) {
        String sql = """
                SELECT id, search_query FROM topics t
                WHERE (videos_fetched_at IS NULL OR videos_fetched_at < now() - make_interval(secs => ?))
                  AND (source = 'seeded' OR EXISTS (SELECT 1 FROM user_interests ui WHERE ui.topic_id = t.id))
                ORDER BY EXISTS (SELECT 1 FROM user_interests ui WHERE ui.topic_id = t.id) DESC,
                         videos_fetched_at NULLS FIRST, id
                """;
        List<SearchTopic> due = new ArrayList<>();
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, maxAge.toSeconds());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    due.add(new SearchTopic(rs.getInt("id"), rs.getString("search_query")));
                }
            }
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
        return due;
    }

    /** The ones among {@code topicIds} that have never been searched on YouTube. */
    List<SearchTopic> neverFetched(Collection<Integer> topicIds) {
        String sql = "SELECT id, search_query FROM topics WHERE id = ANY (?) AND videos_fetched_at IS NULL ORDER BY id";
        List<SearchTopic> missing = new ArrayList<>();
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setArray(1, conn.createArrayOf("integer", topicIds.toArray()));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    missing.add(new SearchTopic(rs.getInt("id"), rs.getString("search_query")));
                }
            }
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
        return missing;
    }

    /** How many YouTube searches were started in the last 24 hours, which is how much quota we've used. */
    int searchesInLastDay() {
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "SELECT count(*) FROM youtube_searches WHERE searched_at > now() - interval '1 day'");
             ResultSet rs = ps.executeQuery()) {
            rs.next();
            return rs.getInt(1);
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * Logs one YouTube search, before it's sent (YouTube charges even if it fails), and deletes
     * the ones too old to count (two days old, which leaves a margin over the one day that
     * counts).
     */
    void recordSearch() {
        try (Connection conn = dataSource.getConnection();
             PreparedStatement prune = conn.prepareStatement(
                     "DELETE FROM youtube_searches WHERE searched_at < now() - interval '2 days'");
             PreparedStatement insert = conn.prepareStatement("INSERT INTO youtube_searches DEFAULT VALUES")) {
            prune.executeUpdate();
            insert.executeUpdate();
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    /** Records that the topic was just searched, so it isn't due again for a week. */
    void markFetched(int topicId) {
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement("UPDATE topics SET videos_fetched_at = now() WHERE id = ?")) {
            ps.setInt(1, topicId);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }
}
