package edu.cpsc488.brainfeed.mastery;

import edu.cpsc488.brainfeed.db.TestDatabase;

import java.util.Map;

/** Videos, quizzes and first answers for the mastery tests, put straight into the test database. */
final class MasteryTestData {

    // answers: question 0 is option 1, question 1 is option 0, question 2 is option 3
    static final String QUIZ = """
            [{"question":"What do plants use?","options":["Sand","Sunlight","Salt","Rocks"],"answerIndex":1,"explanation":"Photosynthesis uses sunlight."},
             {"question":"Where does it happen?","options":["Leaves","Roots","Seeds","Soil"],"answerIndex":0,"explanation":"Leaves have chloroplasts."},
             {"question":"What gas comes out?","options":["Helium","Neon","Argon","Oxygen"],"answerIndex":3,"explanation":"Plants give off oxygen."}]
            """;
    static final int[] ANSWERS = {1, 0, 3};
    static final Map<String, Integer> ANSWER_BY_QUESTION = Map.of(
            "What do plants use?", 1, "Where does it happen?", 0, "What gas comes out?", 3);
    // choice 2 is wrong for every question in QUIZ
    static final int WRONG = 2;

    private MasteryTestData() {
    }

    /** A video in {@code topic} with the 3-question QUIZ. */
    static void quizVideo(String youtubeId, String topic) {
        TestDatabase.addVideo(youtubeId, TestDatabase.topicId(topic));
        TestDatabase.exec("INSERT INTO video_study (youtube_id, summary, questions, model) VALUES (?, 'Plants make food.', CAST(? AS jsonb), 'test')",
                youtubeId, QUIZ);
    }

    /** A first answer, {@code minutesAgo} minutes ago. */
    static void answer(long userId, String youtubeId, int question, boolean correct, int minutesAgo) {
        TestDatabase.exec("""
                INSERT INTO quiz_attempts (user_id, youtube_id, question_index, choice, correct, points, answered_at)
                VALUES (?, ?, ?, ?, ?, ?, now() - (? * interval '1 minute'))
                """, userId, youtubeId, question, correct ? ANSWERS[question] : WRONG, correct, correct ? 10 : 0, minutesAgo);
    }

    /**
     * Two quiz videos in Algebra 2 and three right first answers across both: exactly enough to
     * unlock the level 2 checkpoint.
     */
    static void readyForLevelTwo(long userId) {
        quizVideo("video000001", "Algebra 2");
        quizVideo("video000002", "Algebra 2");
        answer(userId, "video000001", 0, true, 30);
        answer(userId, "video000001", 1, true, 29);
        answer(userId, "video000002", 0, true, 28);
    }
}
