package edu.cpsc488.brainfeed.review;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import edu.cpsc488.brainfeed.ApiException;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// Plain unit tests for the small pieces: reading stored questions, grouping, and input checks.
class MissedQuestionHelpersTest {

    static final ObjectMapper MAPPER = new ObjectMapper();

    static JsonNode node(String json) throws Exception {
        return MAPPER.readTree("{\"v\":" + json + "}").get("v");
    }

    @Test
    void aGoodStoredQuestionIsRead() {
        var stored = MissedQuestionRepository.parse(
                "{\"question\":\"Q?\",\"options\":[\"a\",\"b\",\"c\",\"d\"],\"answerIndex\":2,\"explanation\":\"Because.\"}")
                .orElseThrow();
        assertEquals("Q?", stored.question());
        assertEquals(List.of("a", "b", "c", "d"), stored.options());
        assertEquals(2, stored.answerIndex());
        assertEquals("Because.", stored.explanation());
    }

    @Test
    void brokenStoredQuestionsAreSkipped() {
        for (String bad : new String[]{null, "", "not json", "null", "[]", "\"text\"",
                "{\"options\":[\"a\",\"b\",\"c\",\"d\"],\"answerIndex\":0,\"explanation\":\"x\"}",
                "{\"question\":\"Q\",\"options\":[\"a\",\"b\",\"c\"],\"answerIndex\":0,\"explanation\":\"x\"}",
                "{\"question\":\"Q\",\"options\":[\"a\",\"b\",\"c\",1],\"answerIndex\":0,\"explanation\":\"x\"}",
                "{\"question\":\"Q\",\"options\":[\"a\",\"b\",\"c\",\"d\"],\"answerIndex\":4,\"explanation\":\"x\"}",
                "{\"question\":\"Q\",\"options\":[\"a\",\"b\",\"c\",\"d\"],\"answerIndex\":\"1\",\"explanation\":\"x\"}",
                "{\"question\":\"Q\",\"options\":[\"a\",\"b\",\"c\",\"d\"],\"answerIndex\":1}"}) {
            assertTrue(MissedQuestionRepository.parse(bad).isEmpty(), String.valueOf(bad));
        }
    }

    static MissedQuestionRepository.Row row(int topicId, String topic, String subject, String youtubeId) {
        return new MissedQuestionRepository.Row(topicId, topic, subject, new MissedQuestionRepository.Question(
                youtubeId, "Video", "Test Channel", 0, "Q?", List.of("a", "b", "c", "d"), 1, Instant.EPOCH));
    }

    @Test
    void groupingKeepsTheNewestFirstOrder() {
        var grouped = MissedQuestionRepository.group(List.of(
                row(25, "Algebra 2", "Math", "video000003"),
                row(2, "Math", null, "video000002"),
                row(25, "Algebra 2", "Math", "video000001")));
        assertEquals(3, grouped.total());
        assertEquals(List.of(25, 2), grouped.topics().stream().map(MissedQuestionRepository.Topic::topicId).toList());
        assertEquals(List.of("video000003", "video000001"), grouped.topics().get(0).questions().stream()
                .map(MissedQuestionRepository.Question::youtubeId).toList());
        assertEquals("Math", grouped.topics().get(0).subject());
        assertNull(grouped.topics().get(1).subject());
    }

    @Test
    void groupingNothingGivesAnEmptyList() {
        var grouped = MissedQuestionRepository.group(List.of());
        assertEquals(0, grouped.total());
        assertTrue(grouped.topics().isEmpty());
    }

    @Test
    void onlyWholeNumbersInRangeAreAccepted() throws Exception {
        assertEquals(0, MissedQuestionController.smallInt(node("0"), 3, "question"));
        assertEquals(2, MissedQuestionController.smallInt(node("2"), 3, "question"));
        for (String bad : new String[]{"3", "-1", "1.0", "1.5", "\"1\"", "null", "true", "[1]", "{}",
                "99999999999", "1e0"}) {
            ApiException e = assertThrows(ApiException.class,
                    () -> MissedQuestionController.smallInt(node(bad), 3, "question"), bad);
            assertEquals(400, e.status());
        }
        assertThrows(ApiException.class, () -> MissedQuestionController.smallInt(null, 3, "question"));
    }

    @Test
    void videoIdsMustLookLikeYouTubes() {
        assertEquals("abc_DEF-123", MissedQuestionController.youtubeId("abc_DEF-123"));
        for (String bad : new String[]{null, "", "short", "video0000001", "video00000!", "../etc/pass"}) {
            assertThrows(ApiException.class, () -> MissedQuestionController.youtubeId(bad), String.valueOf(bad));
        }
    }
}
