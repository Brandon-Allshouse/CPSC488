package edu.cpsc488.brainfeed.feed;

import com.fasterxml.jackson.databind.JsonNode;
import edu.cpsc488.brainfeed.ApiException;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Reads the numbers people send us (query strings like ?page=2 and JSON fields like "choice": 1)
 * and turns anything that isn't a whole number in range, such as "abc", "1.5", "", -1 or
 * 99999999999999999999, into a 400 with a plain message instead of a 500. Shared so every route
 * says the same thing for the same mistake.
 */
public final class NumberInput {

    static final String PICK_A_TOPIC = "Pick at least one topic.";
    static final String TOO_MANY_TOPICS = "Too many topics.";
    static final String TOPIC_IDS_NOT_NUMBERS = "Topic ids must be whole numbers.";
    // Plain ASCII digits with an optional minus. Java's own parsing also takes "+5" and digits from
    // other scripts ("٣"), which nobody types into a number box and which a log or a later check
    // could read differently, so those are refused first.
    private static final Pattern WHOLE_NUMBER = Pattern.compile("-?[0-9]+");

    /** Static helpers only. */
    private NumberInput() {
    }

    /**
     * A ?topics=1,2,3 list: 1 to {@link FeedController#MAX_TOPICS_PER_REQUEST} whole numbers, in the
     * order given (duplicates kept; callers drop them). Missing, blank, empty pieces ("1,,2") or
     * anything that isn't a whole number is a 400.
     */
    public static List<Integer> topicIds(String param) {
        if (param == null || param.isBlank()) {
            throw ApiException.badRequest(PICK_A_TOPIC);
        }
        // The split stops one piece past the limit, so a huge list isn't split all the way just to
        // be refused.
        String[] parts = param.split(",", FeedController.MAX_TOPICS_PER_REQUEST + 2);
        if (parts.length > FeedController.MAX_TOPICS_PER_REQUEST) {
            throw ApiException.badRequest(TOO_MANY_TOPICS);
        }
        List<Integer> ids = new ArrayList<>(parts.length);
        for (String part : parts) {
            Long id = parse(part);
            if (id == null || id != id.intValue()) {
                throw ApiException.badRequest(TOPIC_IDS_NOT_NUMBERS);
            }
            ids.add(id.intValue());
        }
        return ids;
    }

    /**
     * A JSON "topicIds": [1, 2] list. Read from a JsonNode rather than List&lt;Integer&gt;, because
     * Jackson would quietly turn 1.5 into 1 and "7" into 7. Strings, decimals, nulls and numbers
     * too big for an int are all a 400.
     */
    public static List<Integer> topicIds(JsonNode node) {
        if (node == null || node.isNull() || (node.isArray() && node.isEmpty())) {
            throw ApiException.badRequest(PICK_A_TOPIC);
        }
        if (!node.isArray()) {
            throw ApiException.badRequest("Send the topic ids as a list, like [1, 2].");
        }
        if (node.size() > FeedController.MAX_TOPICS_PER_REQUEST) {
            throw ApiException.badRequest(TOO_MANY_TOPICS);
        }
        List<Integer> ids = new ArrayList<>(node.size());
        for (JsonNode id : node) {
            if (!id.isIntegralNumber() || !id.canConvertToInt()) {
                throw ApiException.badRequest(TOPIC_IDS_NOT_NUMBERS);
            }
            ids.add(id.intValue());
        }
        return ids;
    }

    /** An optional whole-number query parameter like ?seed=; {@code fallback} when it's missing or blank. */
    public static long wholeNumber(String param, String label, long fallback) {
        if (param == null || param.isBlank()) {
            return fallback;
        }
        Long value = parse(param);
        if (value == null) {
            throw ApiException.badRequest(label + " must be a whole number.");
        }
        return value;
    }

    /** Like {@link #wholeNumber(String, String, long)}, but it also has to be from min to max. */
    public static int wholeNumber(String param, String label, int fallback, int min, int max) {
        String outOfRange = label + " must be a whole number from " + min + " to " + max + ".";
        if (param == null || param.isBlank()) {
            return fallback;
        }
        Long value = parse(param);
        if (value == null || value < min || value > max) {
            throw ApiException.badRequest(outOfRange);
        }
        return value.intValue();
    }

    /**
     * The text as a number if it's plain digits (an optional minus, spaces around it ignored) that
     * fit in a long, otherwise null. Never throws, so callers choose the message.
     */
    public static Long parse(String text) {
        if (text == null) {
            return null;
        }
        String trimmed = text.strip();
        if (!WHOLE_NUMBER.matcher(trimmed).matches()) {
            return null;
        }
        try {
            return Long.parseLong(trimmed);
        } catch (NumberFormatException e) {
            // more digits than a long holds
            return null;
        }
    }

    /**
     * A JSON whole number from 0 to below {@code limit}, like a quiz's question or choice index.
     * Read from a JsonNode so "1", 1.5, true and null are refused instead of coerced.
     */
    public static int index(JsonNode node, int limit, String label) {
        if (node == null || !node.isIntegralNumber() || !node.canConvertToInt()
                || node.intValue() < 0 || node.intValue() >= limit) {
            throw ApiException.badRequest(label + " must be a whole number from 0 to " + (limit - 1) + ".");
        }
        return node.intValue();
    }
}
