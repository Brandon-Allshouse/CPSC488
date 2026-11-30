package edu.cpsc488.brainfeed.db;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

// The performance indexes in R__schema.sql exist, the ones it replaced are gone, and deletes still
// cascade the same way.
class PerformanceIndexesTest {

    @BeforeEach
    void setUp() {
        TestDatabase.reset();
    }

    private static long index(String name) {
        return TestDatabase.number("SELECT count(*) FROM pg_indexes WHERE schemaname = 'public' AND indexname = ?", name);
    }

    @Test
    void theNewIndexesExistAndTheReplacedOnesAreGone() {
        for (String name : new String[]{"user_video_feedback_youtube_id_idx", "watch_history_youtube_id_idx",
                "saved_videos_youtube_id_idx", "quiz_attempts_youtube_id_idx", "user_interests_topic_id_idx",
                "quiz_attempts_missed_idx", "quiz_attempts_scores_idx"}) {
            assertEquals(1, index(name), name);
        }
        assertEquals(0, index("quiz_attempts_answered_at_idx"));
        assertEquals(0, index("saved_videos_user_id_idz"));
        assertEquals(0, index("topic_readings_fetched_at_idx"));
    }

    @Test
    void deletingAVideoStillCleansUpEveryonesRows() {
        long user = TestDatabase.addUser("testuser");
        int math = TestDatabase.topicId("Math");
        TestDatabase.addVideo("video000001", math);
        TestDatabase.exec("INSERT INTO user_video_feedback (user_id, youtube_id, feedback) VALUES (?, 'video000001', 'liked')", user);
        TestDatabase.exec("INSERT INTO watch_history (user_id, youtube_id) VALUES (?, 'video000001')", user);
        TestDatabase.exec("INSERT INTO saved_videos (user_id, youtube_id) VALUES (?, 'video000001')", user);
        TestDatabase.exec("""
                INSERT INTO video_study (youtube_id, summary, questions, model) VALUES ('video000001', 'A summary.',
                '[{"question":"Q?","options":["a","b","c","d"],"answerIndex":0,"explanation":"e"}]', 'test')""");
        TestDatabase.exec("INSERT INTO quiz_attempts (user_id, youtube_id, question_index, choice, correct, points) "
                + "VALUES (?, 'video000001', 0, 0, true, 10)", user);

        TestDatabase.exec("DELETE FROM videos WHERE youtube_id = 'video000001'");

        assertEquals(0, TestDatabase.number("SELECT count(*) FROM user_video_feedback"));
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM watch_history"));
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM saved_videos"));
        // the answer stays, so the points do too
        assertEquals(10, TestDatabase.number("SELECT points FROM quiz_attempts WHERE youtube_id IS NULL"));
    }
}
