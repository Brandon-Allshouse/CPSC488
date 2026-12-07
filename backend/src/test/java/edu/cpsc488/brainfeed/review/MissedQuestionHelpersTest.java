package edu.cpsc488.brainfeed.review;

import edu.cpsc488.brainfeed.ApiException;
import edu.cpsc488.brainfeed.feed.FeedController;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// Plain unit tests for the small pieces: reading stored questions, grouping, and input checks.
class MissedQuestionHelpersTest {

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
        return row(topicId, topic, subject, youtubeId, true);
    }

    static MissedQuestionRepository.Row row(int topicId, String topic, String subject, String youtubeId, boolean due) {
        return new MissedQuestionRepository.Row(topicId, topic, subject, new MissedQuestionRepository.Question(
                youtubeId, "Video", "Test Channel", 0, "Q?", List.of("a", "b", "c", "d"), 1, Instant.EPOCH,
                Instant.EPOCH.plusSeconds(600), due));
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
        assertEquals(0, grouped.due());
        assertTrue(grouped.topics().isEmpty());
    }

    @Test
    void groupingCountsHowManyAreDueNow() {
        var grouped = MissedQuestionRepository.group(List.of(
                row(25, "Algebra 2", "Math", "video000003", false),
                row(2, "Math", null, "video000002", true),
                row(25, "Algebra 2", "Math", "video000001", true)));
        assertEquals(3, grouped.total());
        assertEquals(2, grouped.due());
        // not-yet-due questions stay in the list, in their place
        assertEquals(List.of("video000003", "video000001"), grouped.topics().get(0).questions().stream()
                .map(MissedQuestionRepository.Question::youtubeId).toList());
    }

    @Test
    void videoIdsMustLookLikeYouTubes() {
        assertEquals("abc_DEF-123", FeedController.checkYoutubeId("abc_DEF-123"));
        for (String bad : new String[]{null, "", "short", "video0000001", "video00000!", "../etc/pass"}) {
            assertThrows(ApiException.class, () -> FeedController.checkYoutubeId(bad), String.valueOf(bad));
        }
    }
}
