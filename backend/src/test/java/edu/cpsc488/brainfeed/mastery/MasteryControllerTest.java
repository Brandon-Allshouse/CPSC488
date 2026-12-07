package edu.cpsc488.brainfeed.mastery;

import edu.cpsc488.brainfeed.ApiException;
import edu.cpsc488.brainfeed.study.StudyMaterial;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

// The response bodies and path checks, without a server or database.
class MasteryControllerTest {

    static final Instant NOW = MasteryRulesTest.NOW;

    static TopicProgress topic(int id, String name, int subjectId, String subject, int level, String status) {
        return new TopicProgress(id, name, subjectId, subject, null, level, level + 1, 0, 3, 0, 2, status,
                "hint", null, false, NOW);
    }

    @Test
    @SuppressWarnings("unchecked")
    void subjectsAreGroupedSortedAndCounted() {
        MasteryRepository.Overview overview = new MasteryRepository.Overview(List.of(
                topic(1, "Math", 1, "Math", 2, "locked"),
                topic(25, "Algebra 2", 1, "Math", 3, "ready"),
                topic(28, "Calculus", 1, "Math", 1, "locked"),
                topic(39, "Mechanics", 3, "Biology", 1, "ready")), null, List.of());
        Map<String, Object> body = MasteryController.overview(overview);

        List<Map<String, Object>> subjects = (List<Map<String, Object>>) body.get("subjects");
        assertEquals(List.of("Biology", "Math"), subjects.stream().map(s -> s.get("subject")).toList());
        Map<String, Object> math = subjects.get(1);
        // the subject's own level is separate from its sub-subjects
        assertEquals("Math", ((Map<String, Object>) math.get("own")).get("topic"));
        assertEquals(2, ((List<?>) math.get("topics")).size());
        assertEquals(1L, math.get("topicsAtLevelTwo"));
        assertNull(subjects.get(0).get("own"));

        Map<String, Object> summary = (Map<String, Object>) body.get("summary");
        assertEquals(4, summary.get("topics"));
        assertEquals(2L, summary.get("atLevelTwo"));
        assertEquals(2L, summary.get("ready"));
        assertNull(body.get("openCheckpoint"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void theOpenCheckpointSaysWhereItLeads() {
        MasteryRepository.Overview overview = new MasteryRepository.Overview(List.of(),
                new MasteryRepository.OpenCheckpoint(9, 25, "Algebra 2", "level", 2, NOW), List.of());
        Map<String, Object> open = (Map<String, Object>) MasteryController.overview(overview).get("openCheckpoint");
        assertEquals(9L, open.get("id"));
        assertEquals("level", open.get("kind"));
        assertEquals(3, open.get("toLevel"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void anOpenPlacementLeadsToLevelTwo() {
        MasteryRepository.Overview overview = new MasteryRepository.Overview(List.of(),
                new MasteryRepository.OpenCheckpoint(9, 25, "Algebra 2", "placement", 0, NOW), List.of());
        Map<String, Object> open = (Map<String, Object>) MasteryController.overview(overview).get("openCheckpoint");
        assertEquals("placement", open.get("kind"));
        assertEquals(2, open.get("toLevel"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void placementsAreListedWithWhatTheyNeed() {
        Placement algebra = new Placement(25, "Algebra 2", 1, "Math", null, 1, "needs_videos",
                "A placement needs quizzes from 3 videos in Algebra 2.", null, 2, 3);
        Map<String, Object> body = MasteryController.overview(new MasteryRepository.Overview(List.of(), null, List.of(algebra)));
        List<Map<String, Object>> placements = (List<Map<String, Object>>) body.get("placements");
        assertEquals(1, placements.size());
        Map<String, Object> placement = placements.get(0);
        assertEquals(25, placement.get("topicId"));
        assertEquals("Math", placement.get("subject"));
        assertEquals(1, placement.get("level"));
        assertEquals(2, placement.get("toLevel"));
        assertEquals("needs_videos", placement.get("status"));
        assertEquals(2, placement.get("videos"));
        assertEquals(3, placement.get("videosNeeded"));
        assertNull(placement.get("retryAt"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void unansweredQuestionsCarryNoAnswer() {
        MasteryRepository.Checkpoint checkpoint = new MasteryRepository.Checkpoint(4, 25, "Algebra 2", "level", 1, NOW, List.of(
                new MasteryRepository.Question(0, "video000001", "Video one", StudyMaterial.Type.TRUE_FALSE, "Q.",
                        StudyMaterial.TRUE_FALSE, null),
                new MasteryRepository.Question(1, "video000002", "Video two", StudyMaterial.Type.MULTIPLE_CHOICE, "R?",
                        List.of("a", "b", "c", "d"), new MasteryRepository.Answer(2, false, 1, "Because."))));
        Map<String, Object> body = MasteryController.checkpoint(checkpoint);
        List<Map<String, Object>> questions = (List<Map<String, Object>>) body.get("questions");
        assertEquals("true_false", questions.get(0).get("type"));
        assertEquals("multiple_choice", questions.get(1).get("type"));
        assertNull(questions.get(0).get("answer"));
        assertFalse(questions.get(0).toString().contains("answerIndex"));
        assertEquals(1, ((Map<String, Object>) questions.get(1).get("answer")).get("answerIndex"));
        assertEquals(2, body.get("toLevel"));
        assertEquals("level", body.get("kind"));
        assertEquals(4, body.get("passMark"));
    }

    @Test
    void aPlacementFromNoLevelStillLeadsToLevelTwo() {
        MasteryRepository.Checkpoint checkpoint = new MasteryRepository.Checkpoint(4, 25, "Algebra 2", "placement", 0, NOW,
                List.of());
        Map<String, Object> body = MasteryController.checkpoint(checkpoint);
        assertEquals("placement", body.get("kind"));
        assertEquals(0, body.get("fromLevel"));
        assertEquals(2, body.get("toLevel"));
        assertEquals(2, MasteryController.toLevel("placement", 1));
        assertEquals(4, MasteryController.toLevel("level", 3));
    }

    @Test
    void aDroppedQuestionHasNoVerdict() {
        Map<String, Object> body = MasteryController.answer(new MasteryRepository.Answered(true, null,
                new MasteryRepository.Progress(4, 0, 0), null, 1, null));
        assertEquals(true, body.get("dropped"));
        assertNull(body.get("correct"));
        assertNull(body.get("answerIndex"));
        assertEquals(false, body.get("finished"));
        assertNull(body.get("result"));
    }

    @Test
    void aFinishedCheckpointSaysHowItEnded() {
        Map<String, Object> body = MasteryController.answer(new MasteryRepository.Answered(false,
                new MasteryRepository.Answer(1, true, 1, "Yes."), new MasteryRepository.Progress(5, 5, 4),
                MasteryRepository.Outcome.PASSED, 2, null));
        assertEquals(true, body.get("finished"));
        assertEquals("passed", body.get("result"));
        assertEquals(2, body.get("level"));
    }

    @Test
    void idsArePlainPositiveNumbers() {
        assertEquals(12L, MasteryController.parseId("12", Integer.MAX_VALUE, "Invalid topic id."));
        for (String bad : new String[]{"0", "-3", "abc", " 12", "1.0", "", "2147483648"}) {
            ApiException error = assertThrows(ApiException.class,
                    () -> MasteryController.parseId(bad, Integer.MAX_VALUE, "Invalid topic id."), bad);
            assertEquals(400, error.status());
            assertEquals("Invalid topic id.", error.getMessage());
        }
    }
}
