package edu.cpsc488.brainfeed;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

// Letters, decimals, huge numbers and other junk in a JSON number field, through the same JSON
// setup as production (App.configure) and RequestBodies.parse. Each one is a plain 400, never a
// 500 and never a quietly changed number.
class JsonNumberFieldsTest {

    // Shaped like the bodies controllers take: a primitive, a boxed number and a list of ids.
    record Body(int count, Long id, List<Integer> ids) {
    }

    ApiServer server;

    @BeforeEach
    void start() {
        server = new ApiServer(routes -> routes.post("/api/test/numbers", ctx -> {
            Body body = RequestBodies.parse(ctx, Body.class);
            ctx.json(Map.of("count", body.count(), "id", String.valueOf(body.id()), "ids", String.valueOf(body.ids())));
        }));
    }

    @AfterEach
    void stop() {
        server.close();
    }

    private HttpResponse<String> post(String json) {
        return server.send("POST", "/api/test/numbers", json);
    }

    @Test
    void realNumbersAreRead() {
        HttpResponse<String> response = post("{\"count\":3,\"id\":42,\"ids\":[1,2]}");
        assertEquals(200, response.statusCode(), response.body());
        assertEquals(3, server.json(response).get("count").asInt());
        assertEquals("42", server.json(response).get("id").asText());
    }

    @Test
    void junkInANumberFieldIsA400() {
        String[] bodies = {
                "{\"count\":\"abc\"}",
                "{\"count\":\"\"}",
                "{\"count\":1.5}",
                "{\"count\":1e3}",
                "{\"count\":99999999999999999999}",
                "{\"count\":NaN}",
                "{\"count\":Infinity}",
                "{\"count\":null}",
                "{\"count\":true}",
                "{\"count\":[1]}",
                "{\"count\":{}}",
                "{\"id\":\"twelve\"}",
                "{\"id\":2.5}",
                "{\"id\":99999999999999999999}",
                "{\"ids\":[\"a\"]}",
                "{\"ids\":[1.5]}",
                "{\"ids\":[99999999999]}",
                "{\"ids\":\"1,2\"}",
                "{\"count\":01}",
                "{\"count\":-}",
                "{\"count\":0x10}",
        };
        for (String body : bodies) {
            HttpResponse<String> response = post(body);
            assertEquals(400, response.statusCode(), body + " -> " + response.body());
            assertEquals(RequestBodies.BAD_FORMAT, server.json(response).get("error").asText(), body);
            // nothing from the parser reaches the client
            assertFalse(response.body().contains("Jackson") || response.body().contains("Cannot"), response.body());
        }
    }

    @Test
    void aNegativeNumberStillParsesSoTheControllerCanSayWhatsWrong() {
        // the range check belongs to each controller, which knows what the number means
        assertEquals(200, post("{\"count\":-1}").statusCode());
    }

    @Test
    void anEmptyBodyIsA400() {
        HttpResponse<String> response = post("");
        assertEquals(400, response.statusCode(), response.body());
    }
}
