package edu.cpsc488.brainfeed;

import io.javalin.http.Context;
import io.javalin.http.HttpResponseException;

/** Shared helper for reading JSON request bodies in controllers. */
public final class RequestBodies {

    /** Static helpers only. */
    // Shown to the user as-is, so it says what to do rather than naming the parser's complaint.
    public static final String BAD_FORMAT = "Something in the request isn't in the right format. Check the values and try again.";

    private RequestBodies() {
    }

    /**
     * Parses the JSON body into {@code type}, turning any parse problem (bad JSON, wrong types,
     * unknown fields) into a 400 instead of a 500.
     */
    public static <T> T parse(Context ctx, Class<T> type) {
        try {
            T body = ctx.bodyAsClass(type);
            if (body == null) {
                throw ApiException.badRequest("Request body is required.");
            }
            return body;
        } catch (ApiException | HttpResponseException e) {
            throw e;
        } catch (Exception e) {
            throw ApiException.badRequest(BAD_FORMAT);
        }
    }
}
