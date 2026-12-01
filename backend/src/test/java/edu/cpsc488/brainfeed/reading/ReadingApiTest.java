package edu.cpsc488.brainfeed.reading;

import com.fasterxml.jackson.databind.JsonNode;
import edu.cpsc488.brainfeed.ApiServer;
import edu.cpsc488.brainfeed.db.TestDatabase;
import edu.cpsc488.brainfeed.feed.FeedController;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.http.HttpResponse;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

// GET /api/readings over real HTTP, so bad input is a 400 (never a 500) all the way through.
class ReadingApiTest {

    static final String TEXT = "Some opening text from the article that is long enough to be worth showing on a card.";

    ApiServer server;
    int math;

    @BeforeEach
    void setUp() {
        TestDatabase.reset();
        ReadingRepository readings = new ReadingRepository(TestDatabase.get());
        ReadingController controller = new ReadingController(readings);
        server = new ApiServer(controller::register);
        math = TestDatabase.topicId("Math");
        readings.save(math, new WikipediaClient.Article(18831, "Mathematics", TEXT));
    }

    @AfterEach
    void stop() {
        server.close();
    }

    @Test
    void guestsGetReadingsForTheirTopics() {
        HttpResponse<String> response = server.get("/api/readings?topics=" + math + "&seed=7");
        assertEquals(200, response.statusCode());
        JsonNode reading = server.json(response).get("readings").get(0);
        assertEquals(math, reading.get("topicId").asInt());
        assertEquals("Math", reading.get("topicName").asText());
        assertEquals("Mathematics", reading.get("title").asText());
        assertEquals(TEXT, reading.get("extract").asText());
        assertEquals("https://en.wikipedia.org/?curid=18831", reading.get("url").asText());
    }

    @Test
    void theSeedIsOptional() {
        assertEquals(1, server.json(server.get("/api/readings?topics=" + math)).get("readings").size());
    }

    @Test
    void otherTopicsGetNothing() {
        int space = TestDatabase.topicId("Space");
        assertEquals(0, server.json(server.get("/api/readings?topics=" + space + ",999999")).get("readings").size());
    }

    @Test
    void badRequestsAre400() {
        assertEquals(400, server.get("/api/readings").statusCode());
        assertEquals(400, server.get("/api/readings?topics=").statusCode());
        assertEquals(400, server.get("/api/readings?topics=math").statusCode());
        assertEquals(400, server.get("/api/readings?topics=1,,2").statusCode());
        assertEquals(400, server.get("/api/readings?topics=99999999999").statusCode());
        assertEquals(400, server.get("/api/readings?topics=1&seed=abc").statusCode());
        String tooMany = IntStream.rangeClosed(1, 201).mapToObj(String::valueOf).collect(Collectors.joining(","));
        assertEquals(400, server.get("/api/readings?topics=" + tooMany).statusCode());
    }

    @Test
    void manyVisitsAreFineButAFloodIsLimitedPerIp() {
        // every request here comes from 127.0.0.1; bad ones count too
        for (int i = 0; i < FeedController.READS_PER_IP_PER_MINUTE - 1; i++) {
            assertEquals(400, server.get("/api/readings").statusCode());
        }
        assertEquals(200, server.get("/api/readings?topics=" + math).statusCode());
        HttpResponse<String> refused = server.get("/api/readings?topics=" + math);
        assertEquals(429, refused.statusCode());
        assertEquals(FeedController.SLOW_DOWN, server.json(refused).get("error").asText());
    }

    @Test
    void parseQueryKeepsOrderAndDropsRepeats() {
        assertEquals(java.util.List.of(3, 1), java.util.List.copyOf(ReadingController.parseQuery("3, 1,3", "-5").topicIds()));
        assertEquals(-5, ReadingController.parseQuery("1", "-5").seed());
        assertThrows(RuntimeException.class, () -> ReadingController.parseQuery(" ", null));
    }
}
