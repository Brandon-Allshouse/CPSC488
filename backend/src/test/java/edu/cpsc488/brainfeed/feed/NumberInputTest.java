package edu.cpsc488.brainfeed.feed;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import edu.cpsc488.brainfeed.ApiException;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

// The shared number checks on their own. NumberInputApiTest sends the same junk over HTTP.
class NumberInputTest {

    static final ObjectMapper MAPPER = new ObjectMapper();

    static JsonNode json(String value) throws Exception {
        return MAPPER.readTree("{\"v\":" + value + "}").get("v");
    }

    // Runs the call, checks it was refused with a 400, and returns the error so its message can be checked.
    private static ApiException refused(org.junit.jupiter.api.function.Executable call) {
        ApiException e = assertThrows(ApiException.class, call);
        assertEquals(400, e.status());
        return e;
    }

    @Test
    void topicIdListsInTheUrl() {
        assertEquals(List.of(3, 1, 3), NumberInput.topicIds(" 3, 1,3 "));
        assertEquals(List.of(-7), NumberInput.topicIds("-7"));
        assertEquals(NumberInput.PICK_A_TOPIC, refused(() -> NumberInput.topicIds((String) null)).getMessage());
        assertEquals(NumberInput.PICK_A_TOPIC, refused(() -> NumberInput.topicIds("  ")).getMessage());
        for (String bad : List.of("abc", "1,", ",1", "1,,2", "1.5", "NaN", "99999999999999999999", "1;2", "0x1",
                "+1", "٣", "2147483648")) {
            assertEquals(NumberInput.TOPIC_IDS_NOT_NUMBERS, refused(() -> NumberInput.topicIds(bad)).getMessage(), bad);
        }
        String tooMany = String.join(",", Collections.nCopies(FeedController.MAX_TOPICS_PER_REQUEST + 1, "1"));
        assertEquals(NumberInput.TOO_MANY_TOPICS, refused(() -> NumberInput.topicIds(tooMany)).getMessage());
    }

    @Test
    void topicIdListsInJson() throws Exception {
        assertEquals(List.of(1, 2), NumberInput.topicIds(json("[1, 2]")));
        assertEquals(NumberInput.PICK_A_TOPIC, refused(() -> NumberInput.topicIds((JsonNode) null)).getMessage());
        assertEquals(NumberInput.PICK_A_TOPIC, refused(() -> NumberInput.topicIds(json("null"))).getMessage());
        assertEquals(NumberInput.PICK_A_TOPIC, refused(() -> NumberInput.topicIds(json("[]"))).getMessage());
        refused(() -> NumberInput.topicIds(json("1")));
        refused(() -> NumberInput.topicIds(json("\"1,2\"")));
        for (String bad : List.of("1.5", "1.0", "\"1\"", "null", "true", "[1]", "99999999999999999999", "1e0")) {
            assertEquals(NumberInput.TOPIC_IDS_NOT_NUMBERS,
                    refused(() -> NumberInput.topicIds(json("[" + bad + "]"))).getMessage(), bad);
        }
        String tooMany = "[" + String.join(",", Collections.nCopies(FeedController.MAX_TOPICS_PER_REQUEST + 1, "1")) + "]";
        assertEquals(NumberInput.TOO_MANY_TOPICS, refused(() -> NumberInput.topicIds(json(tooMany))).getMessage());
    }

    @Test
    void optionalWholeNumbers() {
        assertEquals(0L, NumberInput.wholeNumber(null, "Seed", 0L));
        assertEquals(0L, NumberInput.wholeNumber(" ", "Seed", 0L));
        assertEquals(-42L, NumberInput.wholeNumber(" -42 ", "Seed", 0L));
        assertEquals(Long.MAX_VALUE, NumberInput.wholeNumber(String.valueOf(Long.MAX_VALUE), "Seed", 0L));
        for (String bad : List.of("abc", "1.5", "NaN", "99999999999999999999", "1e3", "+1", "--1", "-")) {
            assertEquals("Seed must be a whole number.",
                    refused(() -> NumberInput.wholeNumber(bad, "Seed", 0L)).getMessage(), bad);
        }
    }

    @Test
    void wholeNumbersInARange() {
        assertEquals(0, NumberInput.wholeNumber(null, "Page", 0, 0, 100));
        assertEquals(100, NumberInput.wholeNumber("100", "Page", 0, 0, 100));
        for (String bad : List.of("-1", "101", "abc", "2.0", "99999999999999999999")) {
            assertEquals("Page must be a whole number from 0 to 100.",
                    refused(() -> NumberInput.wholeNumber(bad, "Page", 0, 0, 100)).getMessage(), bad);
        }
    }

    @Test
    void onlyPlainDigitsAreNumbers() {
        assertEquals(42L, NumberInput.parse(" 42 "));
        assertEquals(-3L, NumberInput.parse("-3"));
        assertEquals(Long.MIN_VALUE, NumberInput.parse(String.valueOf(Long.MIN_VALUE)));
        // Java's parser would take the plus sign and these Arabic-Indic and full-width digits
        for (String bad : List.of("+3", "٣", "３", "", " ", "3 4", "9223372036854775808", "1_000")) {
            assertEquals(null, NumberInput.parse(bad), bad);
        }
        assertEquals(null, NumberInput.parse(null));
    }

    @Test
    void indexesLikeAQuizChoice() throws Exception {
        assertEquals(0, NumberInput.index(json("0"), 4, "Choice"));
        assertEquals(3, NumberInput.index(json("3"), 4, "Choice"));
        for (String bad : List.of("4", "-1", "1.0", "1.5", "\"1\"", "null", "true", "[1]", "{}", "99999999999", "1e0")) {
            assertEquals("Choice must be a whole number from 0 to 3.",
                    refused(() -> NumberInput.index(json(bad), 4, "Choice")).getMessage(), bad);
        }
        refused(() -> NumberInput.index(null, 4, "Choice"));
    }
}
