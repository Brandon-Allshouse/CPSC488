package edu.cpsc488.brainfeed.topics;

import edu.cpsc488.brainfeed.db.TestDatabase;
import edu.cpsc488.brainfeed.feed.Topic;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

// Runs against the real test database (see TestDatabase).
class AiTopicRepositoryTest {

    static final AiTopicRepository.Limits ROOMY = new AiTopicRepository.Limits(10, 200, 40, 2000);

    AiTopicRepository repository;
    long user;
    int space;
    int explore;

    @BeforeEach
    void setUp() {
        repository = new AiTopicRepository(TestDatabase.get());
        TestDatabase.reset();
        user = TestDatabase.addUser("testuser");
        space = TestDatabase.topicId("Space");
        explore = TestDatabase.topicId("Explore");
    }

    private AiTopicRepository.Result add(long userId, String name, AiTopicRepository.Limits limits) {
        return repository.add(userId, name, name.toLowerCase() + " explained",
                catalog -> TopicMatcher.find(name, catalog, true),
                catalog -> SubjectGuesser.guess(name, catalog), limits);
    }

    @Test
    void addsATopicUnderItsGuessedSubject() {
        AiTopicRepository.Result result = add(user, "Black Holes", ROOMY);
        assertEquals(AiTopicRepository.Outcome.ADDED, result.outcome());
        Topic topic = result.topic();
        assertEquals("Black Holes", topic.name());
        assertEquals(space, topic.parentId());
        assertTrue(topic.ai());
        // stored as AI-made, with who added it, waiting for review
        assertEquals("ai", TestDatabase.text("SELECT source FROM topics WHERE id = ?", topic.id()));
        assertEquals(user, TestDatabase.number("SELECT created_by FROM topics WHERE id = ?", topic.id()));
        assertNull(TestDatabase.text("SELECT reviewed_at FROM topics WHERE id = ?", topic.id()));
        assertEquals("black holes explained", TestDatabase.text("SELECT search_query FROM topics WHERE id = ?", topic.id()));
        // and only its followers see it until the review passes it (SECURITY.md gap 17)
        assertTrue(topic.waiting());
        assertEquals("f", TestDatabase.text("SELECT listed FROM topics WHERE id = ?", topic.id()));
    }

    @Test
    void unknownTopicsGoToExplore() {
        assertEquals(explore, add(user, "Knitting", ROOMY).topic().parentId());
    }

    @Test
    void anExistingTopicIsReturnedNotDuplicated() {
        AiTopicRepository.Result result = add(user, "algebra 2", ROOMY);
        assertEquals(AiTopicRepository.Outcome.EXISTS, result.outcome());
        assertEquals(TestDatabase.topicId("Algebra 2"), result.topic().id());
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM topics WHERE source = 'ai'"));
    }

    @Test
    void removedNamesCannotComeBackInAnyForm() {
        TestDatabase.exec("INSERT INTO banned_topic_names (name_lower, reason) VALUES ('black holes', 'test')");
        assertEquals(AiTopicRepository.Outcome.BANNED, add(user, "Black Holes", ROOMY).outcome());
        assertEquals(AiTopicRepository.Outcome.BANNED, add(user, "Black Hole", ROOMY).outcome());
        assertTrue(repository.isBanned("BLACK HOLES"));
        assertFalse(repository.isBanned("Comets"));
    }

    @Test
    void eachUserHasADailyLimit() {
        AiTopicRepository.Limits two = new AiTopicRepository.Limits(2, 200, 40, 2000);
        add(user, "Comets", two);
        add(user, "Nebulae", two);
        assertEquals(AiTopicRepository.Outcome.USER_LIMIT, add(user, "Quasars", two).outcome());
        long other = TestDatabase.addUser("otheruser");
        assertEquals(AiTopicRepository.Outcome.ADDED, add(other, "Pulsars", two).outcome());
    }

    @Test
    void addsFromYesterdayDontCount() {
        AiTopicRepository.Limits one = new AiTopicRepository.Limits(1, 200, 40, 2000);
        add(user, "Comets", one);
        TestDatabase.exec("UPDATE topics SET created_at = now() - interval '25 hours' WHERE source = 'ai'");
        assertEquals(AiTopicRepository.Outcome.ADDED, add(user, "Nebulae", one).outcome());
    }

    @Test
    void thereIsADailyLimitForEveryone() {
        AiTopicRepository.Limits one = new AiTopicRepository.Limits(10, 1, 40, 2000);
        add(user, "Comets", one);
        long other = TestDatabase.addUser("otheruser");
        assertEquals(AiTopicRepository.Outcome.DAILY_LIMIT, add(other, "Nebulae", one).outcome());
    }

    @Test
    void theCatalogIsCapped() {
        int topics = (int) TestDatabase.number("SELECT count(*) FROM topics");
        assertEquals(AiTopicRepository.Outcome.CATALOG_FULL,
                add(user, "Comets", new AiTopicRepository.Limits(10, 200, 40, topics)).outcome());
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM topics WHERE source = 'ai'"));
    }

    @Test
    void followAddsAnInterestOnceAndStopsAtTheLimit() {
        int math = TestDatabase.topicId("Math");
        assertTrue(repository.follow(user, math, 2));
        assertTrue(repository.follow(user, math, 2));
        assertEquals(1, TestDatabase.number("SELECT count(*) FROM user_interests WHERE user_id = ?", user));
        assertTrue(repository.follow(user, space, 2));
        assertFalse(repository.follow(user, explore, 2));
        // already following is still fine at the limit
        assertTrue(repository.follow(user, space, 2));
        assertTrue(repository.isFollowing(user, space));
        assertFalse(repository.isFollowing(user, explore));
    }

    @Test
    void placeMovesToAnExistingSubjectAndSetsTheQuery() {
        int knitting = add(user, "Knitting", ROOMY).topic().id();
        int art = TestDatabase.topicId("Art");
        assertTrue(repository.place(knitting, new AiTopicRepository.Placement("art", "knitting for beginners"), ROOMY));
        assertEquals(art, TestDatabase.number("SELECT parent_id FROM topics WHERE id = ?", knitting));
        assertEquals("knitting for beginners", TestDatabase.text("SELECT search_query FROM topics WHERE id = ?", knitting));
        assertTrue(repository.pending(knitting).isEmpty());
    }

    @Test
    void placeCanMakeANewSubject() {
        int bread = add(user, "Sourdough", ROOMY).topic().id();
        repository.place(bread, new AiTopicRepository.Placement("Cooking", null), ROOMY);
        long cooking = TestDatabase.number("SELECT id FROM topics WHERE name = 'Cooking' AND parent_id IS NULL");
        assertEquals(cooking, TestDatabase.number("SELECT parent_id FROM topics WHERE id = ?", bread));
        // the search query wasn't usable, so it kept the old one
        assertEquals("sourdough explained", TestDatabase.text("SELECT search_query FROM topics WHERE id = ?", bread));
        // the new subject is already reviewed, so it isn't reviewed again
        assertEquals(List.of(), repository.unreviewed(10));
    }

    @Test
    void aBroadFieldBecomesASubjectItself() {
        int cooking = add(user, "Cooking", ROOMY).topic().id();
        repository.place(cooking, new AiTopicRepository.Placement("Cooking", null), ROOMY);
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM topics WHERE id = ? AND parent_id IS NOT NULL", cooking));
    }

    @Test
    void placeKeepsTheTopicWhereItIsWhenTheSubjectCannotBeUsed() {
        int knitting = add(user, "Knitting", ROOMY).topic().id();
        add(user, "Comets", ROOMY);
        // a typed topic's name, a banned name, Explore itself, and no room for another subject
        repository.place(knitting, new AiTopicRepository.Placement("Comets", null), ROOMY);
        assertEquals(explore, TestDatabase.number("SELECT parent_id FROM topics WHERE id = ?", knitting));
        TestDatabase.exec("UPDATE topics SET reviewed_at = NULL WHERE id = ?", knitting);
        TestDatabase.exec("INSERT INTO banned_topic_names (name_lower, reason) VALUES ('crafts', 'test')");
        repository.place(knitting, new AiTopicRepository.Placement("Crafts", null), ROOMY);
        int subjects = (int) TestDatabase.number("SELECT count(*) FROM topics WHERE parent_id IS NULL");
        repository.place(knitting, new AiTopicRepository.Placement("Hobbies", null),
                new AiTopicRepository.Limits(10, 200, subjects, 2000));
        assertEquals(explore, TestDatabase.number("SELECT parent_id FROM topics WHERE id = ?", knitting));
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM topics WHERE name IN ('Crafts', 'Hobbies')"));
    }

    @Test
    void removeFlaggedDeletesBansAndLogsIt() {
        int topic = add(user, "Bad Topic", ROOMY).topic().id();
        TestDatabase.exec("INSERT INTO user_interests (user_id, topic_id) VALUES (?, ?)", user, topic);
        assertTrue(repository.removeFlagged(topic, "Removed automatically"));
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM topics WHERE id = ?", topic));
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM user_interests WHERE topic_id = ?", topic));
        assertTrue(repository.isBanned("bad topics"));
        assertEquals("remove_topic", TestDatabase.text("SELECT action FROM admin_actions WHERE admin_id IS NULL"));
        assertEquals("Bad Topic (#" + topic + ")", TestDatabase.text("SELECT target FROM admin_actions"));
        // a second time there's nothing left to remove
        assertFalse(repository.removeFlagged(topic, "again"));
    }

    @Test
    void seededTopicsCanNeverBeRemovedOrMovedByTheReview() {
        int math = TestDatabase.topicId("Math");
        assertFalse(repository.removeFlagged(math, "x"));
        assertFalse(repository.place(math, new AiTopicRepository.Placement("Space", null), ROOMY));
        assertEquals(Optional.empty(), repository.pending(math));
    }

    @Test
    void unreviewedListsWaitingTopicsOldestFirst() {
        int first = add(user, "Comets", ROOMY).topic().id();
        int second = add(user, "Nebulae", ROOMY).topic().id();
        assertEquals(List.of(first, second), repository.unreviewed(10).stream().map(AiTopicRepository.Pending::id).toList());
        repository.markReviewed(first);
        assertEquals(List.of(second), repository.unreviewed(10).stream().map(AiTopicRepository.Pending::id).toList());
    }

    @Test
    void placeCanPutATopicUnderASeededSubSubject() {
        int cissp = add(user, "CISSP", ROOMY).topic().id();
        TestDatabase.exec("UPDATE topics SET parent_id = ? WHERE id = ?", TestDatabase.topicId("Business"), cissp);
        repository.place(cissp, new AiTopicRepository.Placement("Cybersecurity", "Security Certifications",
                "CISSP exam prep"), ROOMY);
        assertEquals(TestDatabase.topicId("Security Certifications"),
                TestDatabase.number("SELECT parent_id FROM topics WHERE id = ?", cissp));
    }

    @Test
    void aSubSubjectFromAnotherSubjectIsIgnored() {
        int knitting = add(user, "Knitting", ROOMY).topic().id();
        repository.place(knitting, new AiTopicRepository.Placement("Art", "Security Certifications", null), ROOMY);
        assertEquals(TestDatabase.topicId("Art"), TestDatabase.number("SELECT parent_id FROM topics WHERE id = ?", knitting));
    }

    @Test
    void aTopicWithTopicsUnderItIsNeverMoved() {
        // an AI-made subject: moving it under a sub-subject would put its topics four levels down
        int cooking = add(user, "Cooking", ROOMY).topic().id();
        repository.place(cooking, new AiTopicRepository.Placement("Cooking", null), ROOMY);
        int bread = add(user, "Sourdough", ROOMY).topic().id();
        TestDatabase.exec("UPDATE topics SET parent_id = ? WHERE id = ?", cooking, bread);
        TestDatabase.exec("UPDATE topics SET review_version = NULL WHERE id = ?", cooking);
        repository.place(cooking, new AiTopicRepository.Placement("Health", "Nutrition", null), ROOMY);
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM topics WHERE id = ? AND parent_id IS NOT NULL", cooking));
    }

    @Test
    void aSecurityExamStartsUnderSecurityCertifications() {
        // the instant guess, before any review
        assertEquals(TestDatabase.topicId("Security Certifications"), add(user, "CISSP", ROOMY).topic().parentId());
    }

    @Test
    void placeRecordsTheReviewVersion() {
        int knitting = add(user, "Knitting", ROOMY).topic().id();
        repository.place(knitting, new AiTopicRepository.Placement("Art", null), ROOMY);
        assertEquals(TopicReviewer.REVIEW_VERSION,
                TestDatabase.number("SELECT review_version FROM topics WHERE id = ?", knitting));
        int other = add(user, "Origami Boats", ROOMY).topic().id();
        repository.markReviewed(other);
        assertEquals(TopicReviewer.REVIEW_VERSION, TestDatabase.number("SELECT review_version FROM topics WHERE id = ?", other));
    }

    @Test
    void topicsFromAnOlderReviewAreQueuedAgain() {
        int first = add(user, "Comets", ROOMY).topic().id();
        int second = add(user, "Nebulae", ROOMY).topic().id();
        repository.place(first, new AiTopicRepository.Placement("Space", null), ROOMY);
        repository.place(second, new AiTopicRepository.Placement("Space", null), ROOMY);
        assertEquals(Optional.empty(), repository.nextStale(TopicReviewer.REVIEW_VERSION));
        assertTrue(repository.pending(first).isEmpty());

        // reviewed before the column existed (NULL counts as version 1)
        TestDatabase.exec("UPDATE topics SET review_version = NULL WHERE id = ?", second);
        AiTopicRepository.Pending stale = repository.nextStale(TopicReviewer.REVIEW_VERSION).orElseThrow();
        assertEquals(second, stale.id());
        assertFalse(stale.firstReview());
        assertFalse(repository.pending(second).orElseThrow().firstReview());
        // a new review version makes every older one stale, oldest first
        assertEquals(first, repository.nextStale(TopicReviewer.REVIEW_VERSION + 1).orElseThrow().id());
        // re-reviews are separate from the first-review queue
        assertEquals(List.of(), repository.unreviewed(10));
    }

    @Test
    void seededTopicsAndAiSubjectsWithTopicsAreNeverReReviewed() {
        int cooking = add(user, "Cooking", ROOMY).topic().id();
        repository.place(cooking, new AiTopicRepository.Placement("Cooking", null), ROOMY);
        int bread = add(user, "Sourdough", ROOMY).topic().id();
        repository.place(bread, new AiTopicRepository.Placement("Cooking", null), ROOMY);
        TestDatabase.exec("UPDATE topics SET review_version = NULL");
        assertEquals(bread, repository.nextStale(TopicReviewer.REVIEW_VERSION).orElseThrow().id());
        repository.place(bread, new AiTopicRepository.Placement("Cooking", null), ROOMY);
        assertEquals(Optional.empty(), repository.nextStale(TopicReviewer.REVIEW_VERSION));
    }

    @Test
    void everyKeywordPlaceIsInTheSeededCatalog() {
        // a renamed seed would quietly turn its keywords off
        for (String name : SubjectGuesser.KEYWORDS.keySet()) {
            assertEquals(1, TestDatabase.number(
                    "SELECT count(*) FROM topics WHERE name = ? AND source = 'seeded' AND parent_id IS NULL", name), name);
        }
        for (String name : SubjectGuesser.SUB_KEYWORDS.keySet()) {
            assertEquals(1, TestDatabase.number("SELECT count(*) FROM topics t JOIN topics p ON p.id = t.parent_id "
                    + "WHERE t.name = ? AND t.source = 'seeded' AND p.parent_id IS NULL", name), name);
        }
    }

    @Test
    void exploreIsASeededSubject() {
        assertEquals("seeded", TestDatabase.text("SELECT source FROM topics WHERE name = 'Explore' AND parent_id IS NULL"));
    }

    @Test
    void aSecondPersonTypingAWaitingTopicsNameGetsThatTopic() {
        long other = TestDatabase.addUser("otheruser");
        int comets = add(user, "Comet Tails", ROOMY).topic().id();
        AiTopicRepository.Result again = add(other, "comet tail", ROOMY);
        assertEquals(AiTopicRepository.Outcome.EXISTS, again.outcome());
        assertEquals(comets, again.topic().id());
        assertTrue(again.topic().waiting());
    }

    @Test
    void newTopicsAreNeverPlacedUnderATopicWaitingForReview() {
        // a typed subject nobody has reviewed yet, whose name would otherwise be the best guess
        int zorbing = (int) TestDatabase.number("INSERT INTO topics (name, search_query, source, created_by) "
                + "VALUES ('Zorbing', 'x', 'ai', ?) RETURNING id", user);
        assertEquals(explore, add(user, "Zorbing Gear", ROOMY).topic().parentId());
        // once it's reviewed, it's used
        TestDatabase.exec("UPDATE topics SET reviewed_at = now() WHERE id = ?", zorbing);
        assertEquals(zorbing, add(user, "Zorbing Hills", ROOMY).topic().parentId());
    }

    @Test
    void holdKeepsAWaitingTopicPrivateAndMarksItReviewed() {
        int knitting = add(user, "Knitting", ROOMY).topic().id();
        assertTrue(repository.hold(knitting));
        assertEquals("t", TestDatabase.text("SELECT held_for_admin FROM topics WHERE id = ?", knitting));
        assertEquals("f", TestDatabase.text("SELECT listed FROM topics WHERE id = ?", knitting));
        assertEquals(List.of(), repository.unreviewed(10));
        assertEquals(TopicReviewer.REVIEW_VERSION, TestDatabase.number("SELECT review_version FROM topics WHERE id = ?", knitting));
        // already reviewed by this version: a late second hold changes nothing
        assertFalse(repository.hold(knitting));
    }

    @Test
    void holdNeverUndoesAnAdminsApproval() {
        int knitting = add(user, "Knitting", ROOMY).topic().id();
        // what AdminRepository.approveAiTopic does, landing while the review is still running
        TestDatabase.exec("UPDATE topics SET reviewed_at = now(), review_version = ? WHERE id = ?",
                TopicReviewer.REVIEW_VERSION, knitting);
        assertFalse(repository.hold(knitting));
        assertEquals("t", TestDatabase.text("SELECT listed FROM topics WHERE id = ?", knitting));
    }

    @Test
    void holdLeavesSeededTopicsAlone() {
        assertFalse(repository.hold(space));
        assertEquals("t", TestDatabase.text("SELECT listed FROM topics WHERE id = ?", space));
    }
}
