package edu.cpsc488.brainfeed.feed;

import edu.cpsc488.brainfeed.ApiException;

/**
 * The feed's length filter, the {@code length} query parameter of GET /api/feed. Only these three
 * values are accepted; anything else is a 400, so nothing from the request ever reaches the SQL
 * except the bounds below, and those go in as placeholders.
 *
 * <p>A video whose length we don't know (saved before lengths were looked up) only shows up under
 * "any": calling it short or long would be a guess.
 */
public enum VideoLength {
    ANY("any", 0, YouTubeClient.MAX_DURATION),
    SHORT("short", 0, VideoLength.SHORT_MAX_SECONDS),
    LONG("long", VideoLength.SHORT_MAX_SECONDS + 1, YouTubeClient.MAX_DURATION);

    /**
     * Up to a minute counts as short. YouTube has allowed Shorts up to 3 minutes since 2024, but a
     * 2-minute explainer is a normal video to most people, and a minute is what people picture
     * when they ask for Shorts.
     */
    public static final int SHORT_MAX_SECONDS = 60;

    public static final String INVALID = "Length must be any, short or long.";

    private final String param;
    final int minSeconds;
    final int maxSeconds;

    VideoLength(String param, int minSeconds, int maxSeconds) {
        this.param = param;
        this.minSeconds = minSeconds;
        this.maxSeconds = maxSeconds;
    }

    /** The value as the query parameter spells it. */
    public String param() {
        return param;
    }

    /** Missing or empty means any; otherwise it has to be exactly one of the three, or it's a 400. */
    public static VideoLength parse(String param) {
        if (param == null || param.isEmpty()) {
            return ANY;
        }
        for (VideoLength length : values()) {
            if (length.param.equals(param)) {
                return length;
            }
        }
        throw ApiException.badRequest(INVALID);
    }
}
