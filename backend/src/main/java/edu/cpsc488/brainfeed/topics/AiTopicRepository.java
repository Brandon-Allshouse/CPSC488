package edu.cpsc488.brainfeed.topics;

import edu.cpsc488.brainfeed.db.Database;
import edu.cpsc488.brainfeed.feed.Topic;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

/**
 * Adds the topics users type to the {@code topics} table (R__schema.sql), within the limits, and
 * applies what the background review decided (moving, re-querying or removing them).
 */
public class AiTopicRepository {

    /** The limits, passed in so tests can use small ones. */
    record Limits(int perUserPerDay, int perDay, int maxSubjects, int maxTopics) {
    }

    /** How {@link AiTopicRepository#add} went. */
    enum Outcome {
        /** the topic was added */
        ADDED,
        /** the topic (or a close match) was already there; that one is returned */
        EXISTS,
        /** an admin or the review removed a topic with this name */
        BANNED,
        /** the user already added their new topics for the day */
        USER_LIMIT,
        /** everyone together already added the day's new topics */
        DAILY_LIMIT,
        /** the catalog holds as many topics as it may */
        CATALOG_FULL,
        /** there's no subject to put it under (the Explore subject is missing) */
        NO_SUBJECT
    }

    /** What happened, the topic the user should now have, and how it matched (null when added). */
    record Result(Outcome outcome, Topic topic, TopicMatcher.Kind kind) {
        /** A result with no topic, for the outcomes that add nothing. */
        static Result of(Outcome outcome) {
            return new Result(outcome, null, null);
        }
    }

    /**
     * An AI-made topic waiting for a review. createdBy is null if that account was deleted.
     * firstReview is false for a topic an older review version already looked at.
     */
    record Pending(int id, String name, Integer parentId, Long createdBy, boolean firstReview) {
    }

    /** What the review decided for a topic that's allowed to stay. subSubject may be null. */
    record Placement(String subject, String subSubject, String searchQuery) {
        /** No sub-subject. */
        Placement(String subject, String searchQuery) {
            this(subject, null, searchQuery);
        }
    }

    /** Where a review's answer puts a topic, before the database limits are checked. */
    sealed interface Target {
        /** leave it where it is */
        record Stay() implements Target {
        }

        /** move it under this existing subject or seeded sub-subject */
        record Under(int parentId) implements Target {
        }

        /** the topic is a broad field: make it a subject */
        record OwnSubject() implements Target {
        }

        /** make a new subject with this name and put it there */
        record NewSubject(String name) implements Target {
        }
    }

    private static final String PENDING_COLUMNS = "id, name, parent_id, created_by, reviewed_at IS NULL AS first_review";

    // Any constant works; it just has to be the same for every caller. Taking it makes creates
    // run one at a time, so the limits below can't be overshot by requests racing each other,
    // and two people typing "Black Hole" and "Black Holes" at once get one topic, not two.
    private static final long CREATE_LOCK = 488_013L;

    private final DataSource dataSource;

    /** Wired up in App. */
    public AiTopicRepository(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    /** The whole catalog, subjects first, for matching names and for the review prompt. */
    List<Topic> catalog() {
        try (Connection conn = dataSource.getConnection()) {
            return catalog(conn);
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    /** True if this name, or its singular or plural, was removed by an admin or the review. */
    boolean isBanned(String name) {
        try (Connection conn = dataSource.getConnection()) {
            return banned(conn, name);
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * Adds {@code name} under the subject {@code subjectFor} picks, unless {@code match} finds it
     * in the catalog first. Both run again here, inside the lock, on the catalog as it is now,
     * because someone may have added the same topic since the caller last looked.
     */
    Result add(long userId, String name, String query, Function<List<Topic>, Optional<TopicMatcher.Match>> match,
               Function<List<Topic>, Optional<Topic>> subjectFor, Limits limits) {
        return Database.inTransaction(dataSource, conn -> {
            lockCatalog(conn);
            List<Topic> catalog = catalog(conn);
            Optional<TopicMatcher.Match> existing = match.apply(catalog);
            if (existing.isPresent()) {
                return new Result(Outcome.EXISTS, existing.get().topic(), existing.get().kind());
            }
            if (banned(conn, name)) {
                return Result.of(Outcome.BANNED);
            }
            if (count(conn, "SELECT count(*) FROM topics WHERE source = 'ai' AND created_by = ? "
                    + "AND created_at > now() - interval '1 day'", userId) >= limits.perUserPerDay()) {
                return Result.of(Outcome.USER_LIMIT);
            }
            if (count(conn, "SELECT count(*) FROM topics WHERE source = 'ai' "
                    + "AND created_at > now() - interval '1 day'", null) >= limits.perDay()) {
                return Result.of(Outcome.DAILY_LIMIT);
            }
            if (catalog.size() >= limits.maxTopics()) {
                return Result.of(Outcome.CATALOG_FULL);
            }
            List<Topic> listed = listedOnly(catalog);
            Optional<Topic> subject = subjectFor.apply(listed);
            if (subject.isEmpty() || !canHoldTopics(subject.get(), byId(listed))) {
                return Result.of(Outcome.NO_SUBJECT);
            }
            return new Result(Outcome.ADDED, insert(conn, subject.get().id(), name, query, userId), null);
        });
    }

    /**
     * Adds the topic to the user's interests, unless they follow {@code maxInterests} already.
     * Returns false only when they're at that limit; following something twice is fine.
     */
    boolean follow(long userId, int topicId, int maxInterests) {
        String sql = """
                INSERT INTO user_interests (user_id, topic_id)
                SELECT ?, ? WHERE (SELECT count(*) FROM user_interests WHERE user_id = ?) < ?
                ON CONFLICT DO NOTHING
                """;
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, userId);
            ps.setInt(2, topicId);
            ps.setLong(3, userId);
            ps.setInt(4, maxInterests);
            if (ps.executeUpdate() == 1) {
                return true;
            }
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
        // Nothing inserted: either they already follow it (fine) or they're at the limit.
        return isFollowing(userId, topicId);
    }

    /** AI-made topics the review hasn't looked at yet, oldest first. */
    List<Pending> unreviewed(int limit) {
        String sql = "SELECT " + PENDING_COLUMNS + " FROM topics "
                + "WHERE source = 'ai' AND reviewed_at IS NULL ORDER BY id LIMIT ?";
        List<Pending> pending = new ArrayList<>();
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, limit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    pending.add(pendingFrom(rs));
                }
            }
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
        return pending;
    }

    /**
     * The oldest AI topic that an older review version placed, to review again. Topics with
     * topics under them are skipped: they're AI-made subjects, which a review never moves, so
     * asking again would only cost model time.
     */
    Optional<Pending> nextStale(int version) {
        String sql = "SELECT " + PENDING_COLUMNS + " FROM topics t "
                + "WHERE source = 'ai' AND reviewed_at IS NOT NULL AND coalesce(review_version, 1) < ? "
                + "AND NOT EXISTS (SELECT 1 FROM topics c WHERE c.parent_id = t.id) ORDER BY id LIMIT 1";
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, version);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(pendingFrom(rs)) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * One topic that's waiting for a review (never reviewed, or reviewed by an older version), or
     * empty if it's gone (an admin removed it), seeded, or already reviewed by this version.
     */
    Optional<Pending> pending(int topicId) {
        String sql = "SELECT " + PENDING_COLUMNS + " FROM topics WHERE id = ? AND source = 'ai' "
                + "AND (reviewed_at IS NULL OR coalesce(review_version, 1) < ?)";
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, topicId);
            ps.setInt(2, TopicReviewer.REVIEW_VERSION);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(pendingFrom(rs)) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * Applies a review that let the topic stay: a better YouTube search, and a better place (see
     * {@link #target}). A subject that can't be used (banned, over the limit) leaves the topic
     * where it is, and so does anything for a topic that has topics under it. Always marks the
     * topic reviewed by this version. Returns false if it's gone.
     */
    boolean place(int topicId, Placement placement, Limits limits) {
        return Database.inTransaction(dataSource, conn -> {
            lockCatalog(conn);
            Optional<Pending> found = lockTopic(conn, topicId);
            if (found.isEmpty()) {
                return false;
            }
            Pending topic = found.get();
            Integer parentId = topic.parentId();
            // Moving a topic that has topics under it could push them past the three levels the feed reads.
            if (placement.subject() != null && !hasChildren(conn, topicId)) {
                Move move = newParent(conn, topic, placement, limits);
                if (!move.stay()) {
                    parentId = move.parentId();
                }
            }
            savePlacement(conn, topicId, parentId, placement.searchQuery());
            return true;
        });
    }

    /**
     * Takes the catalog lock for the rest of the transaction, so adds and placements run one at a
     * time (see CREATE_LOCK). Always the first thing those transactions do.
     */
    private static void lockCatalog(Connection conn) throws SQLException {
        try (PreparedStatement lock = conn.prepareStatement("SELECT pg_advisory_xact_lock(?)")) {
            lock.setLong(1, CREATE_LOCK);
            lock.execute();
        }
    }

    /** The AI-made topic, locked until the transaction ends, or empty if it's gone. */
    private static Optional<Pending> lockTopic(Connection conn, int topicId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT " + PENDING_COLUMNS + " FROM topics WHERE id = ? AND source = 'ai' FOR UPDATE")) {
            ps.setInt(1, topicId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(pendingFrom(rs)) : Optional.empty();
            }
        }
    }

    /** Saves where the review put the topic and its better search (null keeps the old one), and marks it reviewed. */
    private static void savePlacement(Connection conn, int topicId, Integer parentId, String searchQuery)
            throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE topics SET parent_id = ?, search_query = coalesce(?, search_query), reviewed_at = now(), "
                        + "review_version = ? WHERE id = ?")) {
            ps.setObject(1, parentId);
            ps.setString(2, searchQuery);
            ps.setInt(3, TopicReviewer.REVIEW_VERSION);
            ps.setInt(4, topicId);
            ps.executeUpdate();
        }
    }

    /** Where the review moves a topic. stay: leave it. Otherwise parentId, which is null to make it a subject. */
    private record Move(boolean stay, Integer parentId) {
        static final Move STAY = new Move(true, null);
    }

    /** Turns the review's target into a move, after checking bans and the subject and topic limits. */
    private static Move newParent(Connection conn, Pending topic, Placement placement, Limits limits) throws SQLException {
        if (banned(conn, placement.subject())) {
            return Move.STAY;
        }
        Target target = target(topic.id(), topic.name(), placement.subject(), placement.subSubject(), catalog(conn));
        return switch (target) {
            case Target.Stay stay -> Move.STAY;
            case Target.Under under -> new Move(false, under.parentId());
            // "Cooking" in Explore becomes the subject Cooking, if there's room for one more.
            case Target.OwnSubject own -> topic.parentId() != null && subjectCount(conn) < limits.maxSubjects()
                    ? new Move(false, null) : Move.STAY;
            case Target.NewSubject made -> subjectCount(conn) >= limits.maxSubjects()
                    || count(conn, "SELECT count(*) FROM topics", null) >= limits.maxTopics()
                    ? Move.STAY
                    : new Move(false, insert(conn, null, made.name(), TopicParser.query(null, made.name()),
                    topic.createdBy()).id());
        };
    }

    /**
     * Where the review's subject and sub-subject put a topic, given the catalog. No database, so
     * it's unit tested and the live measurement uses the same rules. The model's words are only
     * matched against what's already there; the one thing it can create is a new subject.
     * <ul>
     *   <li>Explore, a denylisted name, or nothing: stay</li>
     *   <li>the topic's own name: it becomes a subject</li>
     *   <li>an existing subject: under it, or under its seeded sub-subject when the model named
     *       one of that subject's (Cybersecurity, Security Certifications)</li>
     *   <li>a seeded sub-subject given as the subject: under that sub-subject</li>
     *   <li>any other existing topic (a typed one): stay, since typed topics never hold others</li>
     *   <li>a topic not everyone can see yet (waiting or held for an admin): stay, so nothing
     *       visible ends up under it</li>
     *   <li>anything else: a new subject, if the name is short enough to be a broad field</li>
     * </ul>
     */
    static Target target(int topicId, String topicName, String subject, String subSubject, List<Topic> catalog) {
        if (subject == null || SubjectGuesser.FALLBACK.equalsIgnoreCase(subject) || TopicDenylist.blocks(subject)) {
            return new Target.Stay();
        }
        String key = TopicNames.matchKey(subject);
        if (key.equals(TopicNames.matchKey(topicName))) {
            return new Target.OwnSubject();
        }
        Optional<Topic> existing = catalog.stream()
                .filter(t -> t.id() != topicId && TopicNames.matchKey(t.name()).equals(key)).findFirst();
        if (existing.isEmpty()) {
            return TopicParser.isNewSubjectName(subject) ? new Target.NewSubject(subject) : new Target.Stay();
        }
        Topic found = existing.get();
        if (found.waiting()) {
            return new Target.Stay();
        }
        if (found.parentId() == null) {
            String subKey = subSubject == null ? null : TopicNames.singularKey(subSubject);
            Optional<Topic> sub = catalog.stream()
                    .filter(t -> !t.ai() && Integer.valueOf(found.id()).equals(t.parentId())
                            && TopicNames.singularKey(t.name()).equals(subKey))
                    .findFirst();
            return new Target.Under(sub.map(Topic::id).orElse(found.id()));
        }
        return canHoldTopics(found, byId(catalog)) ? new Target.Under(found.id()) : new Target.Stay();
    }

    /** A subject, or a seeded sub-subject right under one. Typed topics never hold other topics. */
    static boolean canHoldTopics(Topic topic, Map<Integer, Topic> byId) {
        if (topic.parentId() == null) {
            return true;
        }
        Topic parent = byId.get(topic.parentId());
        return !topic.ai() && parent != null && parent.parentId() == null;
    }

    /** The catalog keyed by topic id, for parent lookups. */
    static Map<Integer, Topic> byId(List<Topic> catalog) {
        Map<Integer, Topic> byId = new HashMap<>();
        catalog.forEach(t -> byId.put(t.id(), t));
        return byId;
    }

    /** One row selected with PENDING_COLUMNS. */
    private static Pending pendingFrom(ResultSet rs) throws SQLException {
        return new Pending(rs.getInt("id"), rs.getString("name"), rs.getObject("parent_id", Integer.class),
                rs.getObject("created_by", Long.class), rs.getBoolean("first_review"));
    }

    /**
     * Removes a topic the review flagged and blocks its name, the same way an admin removal does
     * (AdminRepository.removeAiTopic), and logs it in admin_actions with no admin, so admins see
     * it next to their own removals. Returns false if it was already gone.
     */
    boolean removeFlagged(int topicId, String reason) {
        return Database.inTransaction(dataSource, conn -> {
            String name;
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT name FROM topics WHERE id = ? AND source = 'ai' FOR UPDATE")) {
                ps.setInt(1, topicId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        return false;
                    }
                    name = rs.getString(1);
                }
            }
            try (PreparedStatement ps = conn.prepareStatement("""
                    INSERT INTO banned_topic_names (name_lower, reason)
                    VALUES (lower(?), ?)
                    ON CONFLICT (name_lower) DO UPDATE SET reason = EXCLUDED.reason
                    """)) {
                ps.setString(1, name);
                ps.setString(2, reason);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = conn.prepareStatement("DELETE FROM topics WHERE id = ?")) {
                ps.setInt(1, topicId);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO admin_actions (admin_id, action, target, reason) VALUES (NULL, 'remove_topic', ?, ?)")) {
                ps.setString(1, cut(name + " (#" + topicId + ")", 100));
                ps.setString(2, reason);
                ps.executeUpdate();
            }
            return true;
        });
    }

    /**
     * Marks a topic reviewed by this version without changing it, e.g. when a re-review's reply was
     * unusable twice, so it isn't asked about again until the version goes up.
     */
    void markReviewed(int topicId) {
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "UPDATE topics SET reviewed_at = now(), review_version = ? WHERE id = ?")) {
            ps.setInt(1, TopicReviewer.REVIEW_VERSION);
            ps.setInt(2, topicId);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * Keeps a topic out of the shared catalog until an admin approves or removes it: the review
     * couldn't clear it (unusable replies on a first review, or a flag on a re-review). Marked
     * reviewed by this version, so it isn't asked about again. Only touches a topic that's still
     * waiting for this review, so it never undoes an admin's approval made in the meantime.
     * Returns false if there was nothing to hold.
     */
    boolean hold(int topicId) {
        String sql = """
                UPDATE topics SET held_for_admin = true, reviewed_at = now(), review_version = ?
                WHERE id = ? AND source = 'ai' AND (reviewed_at IS NULL OR coalesce(review_version, 1) < ?)
                """;
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, TopicReviewer.REVIEW_VERSION);
            ps.setInt(2, topicId);
            ps.setInt(3, TopicReviewer.REVIEW_VERSION);
            return ps.executeUpdate() == 1;
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    /** Every topic, subjects first, read on this connection (so inside the lock when one is held). */
    private static List<Topic> catalog(Connection conn) throws SQLException {
        String sql = "SELECT id, name, parent_id, source, listed FROM topics ORDER BY parent_id IS NOT NULL, id";
        List<Topic> topics = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                topics.add(map(rs));
            }
        }
        return topics;
    }

    /** Inserts an AI topic. A new subject (null parent) counts as reviewed; a typed one waits for review. */
    private static Topic insert(Connection conn, Integer parentId, String name, String query, Long userId)
            throws SQLException {
        String sql = """
                INSERT INTO topics (parent_id, name, search_query, source, created_by, reviewed_at, review_version)
                VALUES (?, ?, ?, 'ai', ?, CASE WHEN ? THEN now() END, CASE WHEN ? THEN ? END)
                RETURNING id, name, parent_id, source, listed
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setObject(1, parentId);
            ps.setString(2, name);
            ps.setString(3, query);
            ps.setObject(4, userId);
            // A subject the review made is already reviewed; a typed topic waits for its review.
            ps.setBoolean(5, parentId == null);
            ps.setBoolean(6, parentId == null);
            ps.setInt(7, TopicReviewer.REVIEW_VERSION);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return map(rs);
            }
        }
    }

    /** Whether any topic sits under this one. */
    private static boolean hasChildren(Connection conn, int topicId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("SELECT 1 FROM topics WHERE parent_id = ? LIMIT 1")) {
            ps.setInt(1, topicId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /** How many subjects (top-level topics) there are. */
    private static int subjectCount(Connection conn) throws SQLException {
        return count(conn, "SELECT count(*) FROM topics WHERE parent_id IS NULL", null);
    }

    /** {@link #isBanned} on an open connection. */
    private static boolean banned(Connection conn, String name) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("SELECT 1 FROM banned_topic_names WHERE name_lower = ANY (?)")) {
            ps.setArray(1, conn.createArrayOf("text", TopicNames.banKeys(name).toArray()));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /** Whether the user already follows this topic. */
    boolean isFollowing(long userId, int topicId) {
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "SELECT 1 FROM user_interests WHERE user_id = ? AND topic_id = ?")) {
            ps.setLong(1, userId);
            ps.setInt(2, topicId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    /** Runs a count query, binding userId as its only parameter when it isn't null. */
    private static int count(Connection conn, String sql, Long userId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            if (userId != null) {
                ps.setLong(1, userId);
            }
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getInt(1);
            }
        }
    }

    /** The first max characters, so a long name fits admin_actions.target. */
    private static String cut(String text, int max) {
        return text.length() <= max ? text : text.substring(0, max);
    }

    /** One topics row; ai is true when source is 'ai', waiting when it isn't listed for everyone yet. */
    private static Topic map(ResultSet rs) throws SQLException {
        return new Topic(rs.getInt("id"), rs.getString("name"), rs.getObject("parent_id", Integer.class),
                "ai".equals(rs.getString("source")), !rs.getBoolean("listed"));
    }

    /**
     * Only the topics everyone can see. New topics are only placed under these, and only these go
     * into the review prompt, so an unreviewed name never steers another topic's review or ends
     * up holding topics other people can see.
     */
    static List<Topic> listedOnly(List<Topic> catalog) {
        return catalog.stream().filter(t -> !t.waiting()).toList();
    }
}
