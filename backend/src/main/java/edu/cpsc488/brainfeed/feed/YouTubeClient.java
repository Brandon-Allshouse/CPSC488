package edu.cpsc488.brainfeed.feed;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;

/**
 * Searches YouTube using the YouTube Data API (search.list), and looks up video descriptions for
 * the LLM summaries (videos.list). Only the backend talks to YouTube, so the API key never ends up
 * in the browser.
 *
 * <p>We treat everything YouTube sends back like user input: video ids have to look like real
 * YouTube ids, titles get control characters removed and a length cap, and a reply that's too
 * big or too slow is dropped.
 *
 * <p>Each search costs 100 of our 10,000 free quota units per day; a description lookup or a
 * length lookup (up to 50 videos) costs 1.
 */
public class YouTubeClient {

    private static final String SEARCH_URL = "https://www.googleapis.com/youtube/v3/search";
    private static final String VIDEOS_URL = "https://www.googleapis.com/youtube/v3/videos";
    /** What a YouTube video id looks like. Every place that takes one from outside checks it against this. */
    public static final Pattern VIDEO_ID = Pattern.compile("^[A-Za-z0-9_-]{11}$");
    /** A video's public page; the id goes on the end. Only ever used with ids that match VIDEO_ID. */
    public static final String WATCH_URL = "https://www.youtube.com/watch?v=";
    // The most search.list and videos.list return per call, and one call costs the same however many.
    static final int RESULTS_PER_CALL = 50;
    static final int MAX_TITLE = 300;
    static final int MAX_CHANNEL = 200;
    // YouTube allows 5,000; StudyPrompt cuts it down much further before it reaches the LLM
    static final int MAX_DESCRIPTION = 5000;
    // a day; YouTube caps uploads at 12 hours. Matches videos_duration_range in R__schema.sql.
    static final int MAX_DURATION = 86_400;
    // A search reply for 50 videos is about 50 KB, so anything near this is wrong.
    static final int MAX_REPLY_BYTES = 1_000_000;
    static final Duration REPLY_TIMEOUT = Duration.ofSeconds(20);
    static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);
    // How long to wait for the reply's headers; REPLY_TIMEOUT then covers the whole body.
    static final Duration HEADERS_TIMEOUT = Duration.ofSeconds(10);
    // YouTube's error reasons are short words like "quotaExceeded"; anything longer is cut for the log.
    static final int MAX_ERROR_REASON = 100;

    private final String apiKey;
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(CONNECT_TIMEOUT)
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    /** @param apiKey YOUTUBE_API_KEY; kept server-side and never logged */
    public YouTubeClient(String apiKey) {
        this.apiKey = apiKey;
    }

    /**
     * Gets up to {@link #RESULTS_PER_CALL} embeddable videos of any length for the search query, with their lengths.
     *
     * @throws IOException if YouTube can't be reached or sends back an error. The message never
     *                     has the API key in it, so it's fine to log.
     */
    public List<Video> search(int topicId, String query) throws IOException, InterruptedException {
        List<Video> videos = parseResults(get(searchUrl(query, apiKey)), topicId);
        if (videos.isEmpty()) {
            return videos;
        }
        // search.list doesn't include the length. One videos.list call covers all 50 for 1 quota
        // unit (a search costs 100). If it fails the videos are still worth having, just unlabelled.
        Map<String, Integer> lengths;
        try {
            lengths = parseDurations(get(durationsUrl(videos.stream().map(Video::youtubeId).toList(), apiKey)));
        } catch (IOException e) {
            lengths = Map.of();
        }
        List<Video> withLengths = new ArrayList<>(videos.size());
        for (Video video : videos) {
            withLengths.add(video.withDuration(lengths.get(video.youtubeId())));
        }
        return withLengths;
    }

    /** GETs a YouTube API URL and parses the JSON reply, with the size and time limits of {@link #send}. */
    private JsonNode get(String url) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(HEADERS_TIMEOUT)
                .header("Accept", "application/json")
                .GET()
                .build();
        HttpResponse<String> response = send(client, request, MAX_REPLY_BYTES, REPLY_TIMEOUT);
        return readBody(response.statusCode(), response.body());
    }

    /**
     * Sends the request and reads the whole reply, refusing one over {@code maxBytes} and giving up
     * after {@code timeout}. HttpRequest.timeout only covers waiting for the headers, so without
     * this a reply that stalls halfway would hang the refresh thread (and with it every later
     * refresh) for good.
     */
    static HttpResponse<String> send(HttpClient client, HttpRequest request, long maxBytes, Duration timeout)
            throws IOException, InterruptedException {
        CompletableFuture<HttpResponse<String>> reply = client.sendAsync(request,
                HttpResponse.BodyHandlers.limiting(HttpResponse.BodyHandlers.ofString(), maxBytes));
        try {
            return reply.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            reply.cancel(true);
            throw new IOException("YouTube took too long to answer");
        } catch (ExecutionException e) {
            // Only the exception type, just in case a message ever includes the URL (and key).
            throw new IOException("YouTube request failed: " + e.getCause().getClass().getSimpleName());
        } catch (InterruptedException e) {
            reply.cancel(true);
            throw e;
        }
    }

    /**
     * The video's full description (videos.list), which the LLM writes its summary from. Costs 1
     * quota unit. Empty if the video has none or the id doesn't look like a YouTube id.
     *
     * @throws IOException if YouTube can't be reached or sends back an error (never includes the key)
     */
    public Optional<String> description(String videoId) throws IOException, InterruptedException {
        if (videoId == null || !VIDEO_ID.matcher(videoId).matches()) {
            return Optional.empty();
        }
        return parseDescription(get(videosUrl(videoId, apiKey)));
    }

    /**
     * Parses YouTube's reply and turns an error status into an IOException. A reply that isn't
     * JSON (an HTML error page from a proxy, say) gets a short message of our own, since the
     * parser's message would quote part of the page into our logs.
     */
    static JsonNode readBody(int status, String text) throws IOException {
        JsonNode body;
        try {
            body = MAPPER.readTree(text == null ? "" : text);
        } catch (IOException e) {
            throw new IOException("YouTube sent back something that isn't JSON (HTTP " + status + ")");
        }
        if (body == null || body.isMissingNode()) {
            throw new IOException("YouTube sent back an empty reply (HTTP " + status + ")");
        }
        if (status != 200) {
            throw new IOException("YouTube returned HTTP " + status + " (" + errorReason(body) + ")");
        }
        return body;
    }

    /** videos.list for one video's description only. */
    static String videosUrl(String videoId, String apiKey) {
        return VIDEOS_URL
                + "?part=snippet&id=" + URLEncoder.encode(videoId, StandardCharsets.UTF_8)
                // only the description, to keep the response small
                + "&fields=" + URLEncoder.encode("items(snippet(description))", StandardCharsets.UTF_8)
                + "&key=" + URLEncoder.encode(apiKey, StandardCharsets.UTF_8);
    }

    /** Pulls the description out of a videos.list response. Newlines are kept; StudyPrompt cleans it. */
    static Optional<String> parseDescription(JsonNode body) {
        String description = body.path("items").path(0).path("snippet").path("description").asText("");
        description = cut(description, MAX_DESCRIPTION);
        return description.isBlank() ? Optional.empty() : Optional.of(description);
    }

    /**
     * Any length and any category, on purpose. We used to ask for under 4 minutes in the
     * "Education" category, but uploaders pick the category themselves and most tech and
     * certification channels use "Science &amp; Technology". For "ISC2 CGRC" that left 6 relevant
     * results out of 45 (the rest was filler), against 40 of 50 with no filters, about half of
     * them short. Broad topics stayed as relevant (Algebra 2: 46 vs 47 of 50) and now get some
     * long lessons too. Safe search, the topic query and admin bans still apply.
     */
    static String searchUrl(String query, String apiKey) {
        return SEARCH_URL
                + "?part=snippet&type=video&maxResults=" + RESULTS_PER_CALL
                + "&videoEmbeddable=true&safeSearch=strict"
                + "&relevanceLanguage=en"
                + "&q=" + URLEncoder.encode(query, StandardCharsets.UTF_8)
                + "&key=" + URLEncoder.encode(apiKey, StandardCharsets.UTF_8);
    }

    /** videos.list for just the lengths of these ids (all already checked against VIDEO_ID). */
    static String durationsUrl(List<String> videoIds, String apiKey) {
        return VIDEOS_URL
                + "?part=contentDetails&maxResults=" + RESULTS_PER_CALL
                + "&id=" + URLEncoder.encode(String.join(",", videoIds), StandardCharsets.UTF_8)
                + "&fields=" + URLEncoder.encode("items(id,contentDetails(duration))", StandardCharsets.UTF_8)
                + "&key=" + URLEncoder.encode(apiKey, StandardCharsets.UTF_8);
    }

    /**
     * Video id to length in seconds, from a videos.list response. YouTube writes lengths as ISO
     * 8601 ("PT12M34S", "P1DT2H"). Anything that doesn't parse, or is outside 0 to MAX_DURATION
     * (the database CHECK), is left out rather than stored wrong.
     */
    static Map<String, Integer> parseDurations(JsonNode body) {
        Map<String, Integer> lengths = new HashMap<>();
        for (JsonNode item : body.path("items")) {
            String id = item.path("id").asText("");
            if (!VIDEO_ID.matcher(id).matches()) {
                continue;
            }
            try {
                long seconds = Duration.parse(item.path("contentDetails").path("duration").asText("")).toSeconds();
                if (seconds >= 0 && seconds <= MAX_DURATION) {
                    lengths.put(id, (int) seconds);
                }
            } catch (DateTimeParseException e) {
                // no usable length, so the card just won't show one
            }
        }
        return lengths;
    }

    /** Turns a search.list response into videos, skipping anything that looks wrong. */
    static List<Video> parseResults(JsonNode body, int topicId) {
        List<Video> videos = new ArrayList<>();
        for (JsonNode item : body.path("items")) {
            String id = item.path("id").path("videoId").asText("");
            JsonNode snippet = item.path("snippet");
            if (!VIDEO_ID.matcher(id).matches()) {
                continue;
            }
            // skip live streams and upcoming premieres
            if (!snippet.path("liveBroadcastContent").asText("none").equals("none")) {
                continue;
            }
            try {
                videos.add(new Video(
                        id,
                        clean(unescapeHtml(snippet.path("title").asText("")), MAX_TITLE),
                        clean(unescapeHtml(snippet.path("channelTitle").asText("")), MAX_CHANNEL),
                        topicId,
                        OffsetDateTime.parse(snippet.path("publishedAt").asText())));
            } catch (DateTimeParseException e) {
                // bad date, skip this one
            }
        }
        return videos;
    }

    /** The short reason YouTube gives for an error, like "quotaExceeded" or "keyInvalid". */
    static String errorReason(JsonNode body) {
        String reason = body.path("error").path("errors").path(0).path("reason").asText("unknown");
        return clean(reason, MAX_ERROR_REASON);
    }

    /**
     * YouTube sends titles HTML-escaped (Don&#39;t). React already escapes text when it shows it,
     * so we change them back to normal characters or users would literally see "&#39;".
     * &amp; has to go last so "&amp;lt;" ends up as "&lt;" and not "<".
     */
    static String unescapeHtml(String s) {
        return s.replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&amp;", "&");
    }

    /** Control characters become spaces, then it's trimmed and cut to {@code maxLength} characters. */
    static String clean(String s, int maxLength) {
        return cut(s.replaceAll("\\p{Cntrl}", " ").strip(), maxLength);
    }

    /**
     * The first maxLength characters, without cutting an emoji (or any other character outside
     * the basic plane) in half, which would leave a broken character in the database.
     */
    static String cut(String s, int maxLength) {
        if (s.length() <= maxLength) {
            return s;
        }
        int end = Character.isHighSurrogate(s.charAt(maxLength - 1)) ? maxLength - 1 : maxLength;
        return s.substring(0, end);
    }
}
