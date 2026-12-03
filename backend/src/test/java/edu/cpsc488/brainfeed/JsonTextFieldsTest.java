package edu.cpsc488.brainfeed;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.http.HttpResponse;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

// A number or true/false in a text field, through the same JSON setup as production
// (App.configure) and RequestBodies.parse. Jackson used to turn {"name": 5} into "5", so a
// playlist called "5" was made from a body the frontend never sends. Now it's a plain 400.
class JsonTextFieldsTest {

    // Shaped like the bodies controllers take, e.g. CreatePlaylistRequest or BanRequest.
    record Body(String name) {
    }

    ApiServer server;

    @BeforeEach
    void start() {
        server = new ApiServer(routes -> routes.post("/api/test/text", ctx -> {
            Body body = RequestBodies.parse(ctx, Body.class);
            ctx.json(Map.of("name", String.valueOf(body.name())));
        }));
    }

    @AfterEach
    void stop() {
        server.close();
    }

    private HttpResponse<String> post(String json) {
        return server.send("POST", "/api/test/text", json);
    }

    @Test
    void textIsRead() {
        HttpResponse<String> response = post("{\"name\":\"Biology notes\"}");
        assertEquals(200, response.statusCode(), response.body());
        assertEquals("Biology notes", server.json(response).get("name").asText());
    }

    @Test
    void aLeftOutOrNullTextFieldIsStillNullSoTheControllerCanSayWhatsMissing() {
        assertEquals("null", server.json(post("{}")).get("name").asText());
        assertEquals("null", server.json(post("{\"name\":null}")).get("name").asText());
    }

    @Test
    void numbersAndTrueOrFalseInATextFieldAreA400() {
        String[] bodies = {
                "{\"name\":5}",
                "{\"name\":-12}",
                "{\"name\":1.5}",
                "{\"name\":99999999999999999999}",
                "{\"name\":true}",
                "{\"name\":false}",
                "{\"name\":[\"a\"]}",
                "{\"name\":{}}",
        };
        for (String body : bodies) {
            HttpResponse<String> response = post(body);
            assertEquals(400, response.statusCode(), body + " -> " + response.body());
            assertEquals(RequestBodies.BAD_FORMAT, server.json(response).get("error").asText(), body);
        }
    }
}
