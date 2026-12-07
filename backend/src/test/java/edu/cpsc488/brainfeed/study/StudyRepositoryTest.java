package edu.cpsc488.brainfeed.study;

import edu.cpsc488.brainfeed.db.TestDatabase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// Runs against the real test database (see TestDatabase).
class StudyRepositoryTest {

    static final StudyMaterial MATERIAL = new StudyMaterial("Plants use sunlight.", List.of(
            new StudyMaterial.Question("What do plants use?", List.of("Sunlight", "Sand", "Salt", "Snow"), 0, "Photosynthesis.")));

    StudyRepository repository;

    @BeforeEach
    void setUp() {
        repository = new StudyRepository(TestDatabase.get());
        TestDatabase.reset();
        TestDatabase.addVideo("video000001", TestDatabase.topicId("Biology"));
    }

    @Test
    void savesAndReadsBackTheSameMaterial() {
        repository.save("video000001", MATERIAL, "gemma4:e4b");
        assertEquals(MATERIAL, repository.find("video000001").orElseThrow());
        assertEquals("gemma4:e4b", TestDatabase.text("SELECT model FROM video_study"));
        assertEquals(1, repository.writtenInLastDay());
    }

    @Test
    void savesWhetherItCameFromTheTranscript() {
        repository.save("video000001", MATERIAL.withSource(StudyMaterial.Source.TRANSCRIPT), "gemma4:e4b");
        assertEquals(StudyMaterial.Source.TRANSCRIPT, repository.find("video000001").orElseThrow().source());
        assertEquals("transcript", TestDatabase.text("SELECT source FROM video_study"));
    }

    @Test
    void descriptionQuizzesSaySoToo() {
        repository.save("video000001", MATERIAL, "gemma4:e4b");
        assertEquals(StudyMaterial.Source.DESCRIPTION, repository.find("video000001").orElseThrow().source());
        assertEquals("description", TestDatabase.text("SELECT source FROM video_study"));
    }

    @Test
    void oldQuizzesWithNoSourceCountAsDescription() {
        // rows written before the column existed
        TestDatabase.exec("""
                INSERT INTO video_study (youtube_id, summary, questions, model)
                VALUES ('video000001', 'Old one.', '[{"question":"Q?","options":["a","b","c","d"],"answerIndex":0,"explanation":"E."}]', 'm')
                """);
        assertEquals(StudyMaterial.Source.DESCRIPTION, repository.find("video000001").orElseThrow().source());
    }

    @Test
    void theDatabaseRefusesAnUnknownSource() {
        assertThrows(RuntimeException.class, () -> TestDatabase.exec("""
                INSERT INTO video_study (youtube_id, summary, questions, model, source)
                VALUES ('video000001', 's', '[{}]', 'm', 'comments')
                """));
    }

    @Test
    void findsWhichVideosOfAPageAlreadyHaveMaterial() {
        TestDatabase.addVideo("video000002", TestDatabase.topicId("Biology"));
        repository.save("video000001", MATERIAL, "gemma4:e4b");
        assertEquals(Set.of("video000001"), repository.withMaterial(List.of("video000001", "video000002", "unknown0001")));
        assertEquals(Set.of(), repository.withMaterial(List.of()));
    }

    @Test
    void theFirstOneWins() {
        repository.save("video000001", MATERIAL, "gemma4:e4b");
        repository.save("video000001", new StudyMaterial("Different.", MATERIAL.questions()), "other");
        assertEquals("Plants use sunlight.", repository.find("video000001").orElseThrow().summary());
    }

    @Test
    void nothingIsSavedForAVideoWeDontHave() {
        // e.g. it was banned while the model was writing
        repository.save("unknown0001", MATERIAL, "gemma4:e4b");
        assertEquals(0, TestDatabase.number("SELECT count(*) FROM video_study"));
    }

    @Test
    void banningTheVideoDeletesItsSummary() {
        repository.save("video000001", MATERIAL, "gemma4:e4b");
        TestDatabase.exec("DELETE FROM videos");
        assertTrue(repository.find("video000001").isEmpty());
    }

    @Test
    void videoInfoIncludesTheTopicName() {
        StudyRepository.VideoInfo info = repository.videoInfo("video000001").orElseThrow();
        assertEquals("Video video000001", info.title());
        assertEquals("Biology", info.topic());
        assertTrue(repository.videoInfo("unknown0001").isEmpty());
    }

    @Test
    void theDatabaseRefusesBadShapes() {
        assertThrows(RuntimeException.class, () -> TestDatabase.exec(
                "INSERT INTO video_study (youtube_id, summary, questions, model) VALUES ('video000001', 's', '{}', 'm')"));
        assertThrows(RuntimeException.class, () -> TestDatabase.exec(
                "INSERT INTO video_study (youtube_id, summary, questions, model) VALUES ('video000001', '', '[{}]', 'm')"));
    }

    @Test
    void savesAndReadsBackEveryQuestionType() {
        StudyMaterial mixed = new StudyMaterial("Plants use sunlight.", List.of(
                MATERIAL.questions().get(0),
                new StudyMaterial.Question("Plants use sand.", StudyMaterial.TRUE_FALSE, 1, "They use light.",
                        StudyMaterial.Type.TRUE_FALSE),
                new StudyMaterial.Question("Plants make sugar by ____.", List.of("photosynthesis", "osmosis", "digestion",
                        "erosion"), 0, "Light to sugar.", StudyMaterial.Type.FILL_BLANK)));
        repository.save("video000001", mixed, "gemma4:e4b");
        assertEquals(mixed, repository.find("video000001").orElseThrow());
        assertEquals("true_false", TestDatabase.text("SELECT questions -> 1 ->> 'type' FROM video_study"));
        assertEquals("multiple_choice", TestDatabase.text("SELECT questions -> 0 ->> 'type' FROM video_study"));
    }

    @Test
    void questionsSavedWithoutATypeAreMultipleChoice() {
        addOldQuiz();
        assertEquals(StudyMaterial.Type.MULTIPLE_CHOICE, repository.find("video000001").orElseThrow().questions().get(0).type());
    }

    @Test
    void theDatabaseRefusesBadQuestionTypes() {
        String insert = "INSERT INTO video_study (youtube_id, summary, questions, model) VALUES ('video000001', 's', CAST(? AS jsonb), 'm')";
        for (String bad : List.of(
                "[{\"type\":\"essay\",\"question\":\"Q\",\"options\":[\"a\",\"b\",\"c\",\"d\"],\"answerIndex\":0,\"explanation\":\"E\"}]",
                "[{\"type\":5,\"question\":\"Q\",\"options\":[\"a\",\"b\",\"c\",\"d\"],\"answerIndex\":0,\"explanation\":\"E\"}]",
                "[{\"type\":\"true_false\",\"question\":\"Q\",\"options\":[\"a\",\"b\",\"c\",\"d\"],\"answerIndex\":0,\"explanation\":\"E\"}]",
                "[{\"type\":\"fill_blank\",\"question\":\"Q\",\"options\":[\"True\",\"False\"],\"answerIndex\":0,\"explanation\":\"E\"}]",
                "[{\"question\":\"Q\",\"options\":[\"a\",\"b\",\"c\"],\"answerIndex\":0,\"explanation\":\"E\"}]")) {
            assertThrows(RuntimeException.class, () -> TestDatabase.exec(insert, bad), bad);
        }
        TestDatabase.exec(insert, "[{\"type\":\"true_false\",\"question\":\"Q\",\"options\":[\"True\",\"False\"],"
                + "\"answerIndex\":1,\"explanation\":\"E\"}]");
    }

    @Test
    void toppingUpAnUntypedQuizStillMatchesItAndSavesTypes() {
        addOldQuiz();
        StudyMaterial old = repository.findOutdated("video000001").orElseThrow();
        StudyMaterial topped = new StudyMaterial(old.summary(), List.of(old.questions().get(0),
                new StudyMaterial.Question("Plants use sand.", StudyMaterial.TRUE_FALSE, 1, "Light.", StudyMaterial.Type.TRUE_FALSE)));
        assertTrue(repository.topUp("video000001", old, topped));
        assertEquals("true_false", TestDatabase.text("SELECT questions -> 1 ->> 'type' FROM video_study"));
    }

    // A row as the 2-question prompt saved it: no quiz_version.
    private static void addOldQuiz() {
        TestDatabase.exec("""
                INSERT INTO video_study (youtube_id, summary, questions, model)
                VALUES ('video000001', 'Old one.', '[{"question":"Q?","options":["a","b","c","d"],"answerIndex":0,"explanation":"E."}]', 'm')
                """);
    }

    @Test
    void newQuizzesAreSavedWithTheCurrentVersionAndNeverToppedUp() {
        repository.save("video000001", MATERIAL, "gemma4:e4b");
        assertEquals(StudyPrompt.QUIZ_VERSION, TestDatabase.number("SELECT quiz_version FROM video_study"));
        // MATERIAL has only one question, but the current prompt wrote it
        assertTrue(repository.findOutdated("video000001").isEmpty());
        assertEquals(Set.of("video000001"), repository.withMaterial(List.of("video000001")));
    }

    @Test
    void anOldShortQuizIsOutdatedUntilToppedUp() {
        addOldQuiz();
        StudyMaterial old = repository.findOutdated("video000001").orElseThrow();
        // a feed page lines it up for a top-up like a video with no quiz
        assertEquals(Set.of(), repository.withMaterial(List.of("video000001")));

        StudyMaterial topped = new StudyMaterial(old.summary(), List.of(old.questions().get(0), MATERIAL.questions().get(0)));
        assertTrue(repository.topUp("video000001", old, topped));
        assertEquals(topped, repository.find("video000001").orElseThrow());
        assertTrue(repository.findOutdated("video000001").isEmpty());
        assertEquals(Set.of("video000001"), repository.withMaterial(List.of("video000001")));
        // a second top-up of the same old quiz finds nothing to change
        assertFalse(repository.topUp("video000001", old, topped));
    }

    @Test
    void topUpsCountTowardTheDailyLimit() {
        addOldQuiz();
        TestDatabase.exec("UPDATE video_study SET created_at = now() - interval '3 days'");
        assertEquals(0, repository.writtenInLastDay());
        StudyMaterial old = repository.findOutdated("video000001").orElseThrow();
        repository.topUp("video000001", old, old);
        assertEquals(1, repository.writtenInLastDay());
    }

    @Test
    void anOldQuizThatAlreadyHasFiveQuestionsIsNotOutdated() {
        String five = MATERIAL_JSON.repeat(5).replace("}{", "},{");
        TestDatabase.exec("INSERT INTO video_study (youtube_id, summary, questions, model) VALUES ('video000001', 's', CAST(? AS jsonb), 'm')",
                "[" + five + "]");
        assertTrue(repository.findOutdated("video000001").isEmpty());
    }

    static final String MATERIAL_JSON = "{\"question\":\"Q?\",\"options\":[\"a\",\"b\",\"c\",\"d\"],\"answerIndex\":0,\"explanation\":\"E.\"}";

    @Test
    void theDatabaseAllowsUpToFiveQuestionsAndAnswersToQuestionFour() {
        String five = "[" + MATERIAL_JSON.repeat(5).replace("}{", "},{") + "]";
        String six = "[" + MATERIAL_JSON.repeat(6).replace("}{", "},{") + "]";
        String insert = "INSERT INTO video_study (youtube_id, summary, questions, model) VALUES ('video000001', 's', CAST(? AS jsonb), 'm')";
        assertThrows(RuntimeException.class, () -> TestDatabase.exec(insert, six));
        TestDatabase.exec(insert, five);

        long user = TestDatabase.addUser("testuser");
        String attempt = "INSERT INTO quiz_attempts (user_id, youtube_id, question_index, choice, correct, points) VALUES (?, 'video000001', ?, 0, true, 10)";
        TestDatabase.exec(attempt, user, 4);
        assertThrows(RuntimeException.class, () -> TestDatabase.exec(attempt, user, 5));
        String clear = "INSERT INTO missed_question_clears (user_id, youtube_id, question_index) VALUES (?, 'video000001', ?)";
        TestDatabase.exec(clear, user, 4);
        assertThrows(RuntimeException.class, () -> TestDatabase.exec(clear, user, 5));
        assertThrows(RuntimeException.class, () -> TestDatabase.exec("UPDATE video_study SET quiz_version = 1"));
    }
}
