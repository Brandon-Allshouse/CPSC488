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
import static org.junit.jupiter.api.Assertions.assertTrue;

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
        readings.save(math, Source.WIKIPEDIA, ReadingSource.Found.page(18831, "Mathematics", TEXT));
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
        // added with the other sources; the fields above are unchanged
        assertTrue(reading.get("id").asLong() > 0);
        assertEquals("wikipedia", reading.get("source").asText());
        assertEquals("Wikipedia", reading.get("sourceName").asText());
        assertEquals("CC BY-SA 4.0", reading.get("license").asText());
        assertEquals("https://creativecommons.org/licenses/by-sa/4.0/", reading.get("licenseUrl").asText());
    }

    @Test
    void readingsFromOtherSourcesComeWithTheirOwnCreditAndLink() {
        ReadingRepository readings = new ReadingRepository(TestDatabase.get());
        readings.save(math, Source.ARXIV, ReadingSource.Found.paper("1312.3824", "An introduction to spinors", TEXT));
        readings.save(math, Source.WIKIVERSITY, ReadingSource.Found.page(2650, "Calculus", TEXT));
        JsonNode list = server.json(server.get("/api/readings?topics=" + math)).get("readings");
        assertEquals(3, list.size());
        java.util.Map<String, JsonNode> bySource = new java.util.HashMap<>();
        list.forEach(reading -> bySource.put(reading.get("source").asText(), reading));
        assertEquals("https://arxiv.org/abs/1312.3824", bySource.get("arxiv").get("url").asText());
        assertEquals("arXiv", bySource.get("arxiv").get("sourceName").asText());
        assertEquals("CC0 1.0", bySource.get("arxiv").get("license").asText());
        assertEquals("https://en.wikiversity.org/?curid=2650", bySource.get("wikiversity").get("url").asText());
        // no picture: an explicit null the page can check
        assertTrue(bySource.get("arxiv").get("image").isNull());
    }

    @Test
    void picturesAndOpenAlexCreditsAreSentWithTheReading() {
        ReadingRepository readings = new ReadingRepository(TestDatabase.get());
        readings.save(math, Source.WIKIPEDIA, ReadingSource.Found.page(18831, "Mathematics", TEXT)
                .withImage(ReadingRepositoryTest.picture()));
        readings.save(math, Source.OPENALEX, ReadingSource.Found.work("W3005917828", "Math research", TEXT,
                "Ada Lovelace and others", 2020, "cc-by"));
        JsonNode list = server.json(server.get("/api/readings?topics=" + math)).get("readings");
        java.util.Map<String, JsonNode> bySource = new java.util.HashMap<>();
        list.forEach(reading -> bySource.put(reading.get("source").asText(), reading));
        JsonNode image = bySource.get("wikipedia").get("image");
        assertEquals(WikiImageTest.URL, image.get("url").asText());
        assertEquals(640, image.get("width").asInt());
        assertEquals(640, image.get("height").asInt());
        assertEquals("CC BY-SA 4.0", image.get("license").asText());
        assertEquals("At09kg, Wattcle, Nefronus", image.get("artist").asText());
        assertEquals("https://commons.wikimedia.org/wiki/File:Photosynthesis_en.svg", image.get("filePage").asText());
        JsonNode work = bySource.get("openalex");
        assertEquals("https://openalex.org/works/W3005917828", work.get("url").asText());
        assertEquals("CC BY", work.get("license").asText());
        assertEquals("https://creativecommons.org/licenses/by/4.0/", work.get("licenseUrl").asText());
        assertEquals("Ada Lovelace and others", work.get("authors").asText());
        assertEquals(2020, work.get("year").asInt());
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
