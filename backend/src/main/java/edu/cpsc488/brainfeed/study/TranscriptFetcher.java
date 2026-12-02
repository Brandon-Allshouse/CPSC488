package edu.cpsc488.brainfeed.study;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import edu.cpsc488.brainfeed.feed.YouTubeClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Gets what's said in a video from its YouTube captions, using yt-dlp (installed in the backend
 * image, see backend/Dockerfile), so quizzes can be about what the video teaches and not only its
 * description.
 *
 * <p>YouTube's API only lets a video's owner download its captions, so this reads the public
 * caption tracks the way the YouTube player does. That's against YouTube's terms of service; the
 * team accepted it for this unreleased class project (SECURITY.md, Known gaps). To stay a light
 * user of it: it only runs for a video we're about to summarize (one at a time, within
 * StudyGenerator's limits), never in bulk, with no cookies or account, and any failure just means
 * the summary is written from the description.
 *
 * <p>Two runs of yt-dlp, so YouTube gets exactly one caption request per video:
 * <ol>
 *   <li>{@code --write-info-json} saves the list of caption tracks (no captions yet).</li>
 *   <li>We pick one track ({@link #chooseTrack}) and {@code --load-info-json} downloads just that
 *       one, without asking YouTube about the video again.</li>
 * </ol>
 */
public class TranscriptFetcher implements StudyGenerator.Transcripts {

    private static final Logger log = LoggerFactory.getLogger(TranscriptFetcher.class);

    /** Where backend/Dockerfile puts yt-dlp. Not configurable, so .env can't point it at another program. */
    public static final Path INSTALLED = Path.of("/opt/yt-dlp/yt-dlp_linux");

    // The track names we pass back to yt-dlp's --sub-langs, which reads them as a regex, so
    // only plain language codes ("en", "en-US", "en-orig") are allowed through.
    static final Pattern LANGUAGE = Pattern.compile("^en(-[A-Za-z0-9]{1,8}){0,2}$");
    // Each run normally takes 1-3 seconds. A stuck one is killed so it can't hold up the queue.
    static final Duration TIMEOUT = Duration.ofSeconds(30);
    // What yt-dlp prints is short (we don't ask it to print anything); this only stops a runaway.
    static final int MAX_OUTPUT_BYTES = 64 * 1024;
    // The info file lists every format and caption track: about 0.5 MB in our tests.
    static final long MAX_INFO_BYTES = 16L * 1024 * 1024;
    // A 47-minute lesson's captions were 0.9 MB of json3. This allows several hours.
    static final long MAX_CAPTION_BYTES = 8L * 1024 * 1024;
    // yt-dlp's own network limits: a socket that's silent this long fails, and each step is
    // retried once. Well inside TIMEOUT, so a slow YouTube shows up as a failure, not a kill.
    static final String SOCKET_TIMEOUT_SECONDS = "10";
    static final String RETRIES = "1";
    // Every file yt-dlp writes is named after this template, so we know where to find them:
    // video.info.json from step 1 and video.<language>.json3 from step 2.
    static final String OUTPUT_TEMPLATE = "video.%(ext)s";
    static final String INFO_FILE = "video.info.json";
    static final String CAPTION_FORMAT = "json3";
    private static final String TEMP_DIR_PREFIX = "brainfeed-captions-";

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** Which caption track to download. automatic is YouTube's speech recognition. */
    record Track(String language, boolean automatic) {
    }

    // After YouTube says "too many requests", asking again only makes the block last longer. In
    // our tests it was still refusing 25 minutes after a burst of about 70 caption requests.
    static final Duration BACK_OFF = Duration.ofHours(1);

    private final Path binary;
    private final ProcessRunner runner;
    private final Clock clock;
    private volatile Instant pausedUntil = Instant.MIN;

    /** Tests pass a fake runner and clock, so yt-dlp never really runs. */
    TranscriptFetcher(Path binary, ProcessRunner runner, Clock clock) {
        this.binary = binary;
        this.runner = runner;
        this.clock = clock;
    }

    /** Uses the yt-dlp in the image, or empty when it isn't there (running outside Docker). */
    public static Optional<TranscriptFetcher> installed() {
        return Files.isExecutable(INSTALLED)
                ? Optional.of(new TranscriptFetcher(INSTALLED, ProcessRunner.system(), Clock.systemUTC()))
                : Optional.empty();
    }

    /**
     * The cleaned transcript ({@link TranscriptCleaner#fromJson3}), or empty if the id isn't a
     * YouTube id, the video has no English captions, or anything goes wrong. Failures are logged
     * in one short line, never with yt-dlp's output.
     */
    @Override
    public Optional<String> transcript(String youtubeId) {
        if (youtubeId == null || !YouTubeClient.VIDEO_ID.matcher(youtubeId).matches()) {
            return Optional.empty();
        }
        if (clock.instant().isBefore(pausedUntil)) {
            return Optional.empty();
        }
        Path dir = null;
        long start = System.nanoTime();
        try {
            dir = Files.createTempDirectory(TEMP_DIR_PREFIX);
            Optional<String> text = fetch(youtubeId, dir);
            if (text.isPresent()) {
                log.info("Got the transcript for video {} in {} ms ({} characters)", youtubeId,
                        TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start), text.get().length());
            }
            return text;
        } catch (IOException e) {
            log.warn("No transcript for video {}: {}", youtubeId, e.getClass().getSimpleName());
            return Optional.empty();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        } finally {
            deleteQuietly(dir);
        }
    }

    /** Both yt-dlp steps in the temp folder dir, then the caption file read and cleaned. */
    private Optional<String> fetch(String youtubeId, Path dir) throws IOException, InterruptedException {
        ProcessRunner.Result listed = runner.run(listCommand(youtubeId), dir, TIMEOUT, MAX_OUTPUT_BYTES);
        if (!listed.ok()) {
            return failed(youtubeId, "listing the captions", listed);
        }
        Optional<JsonNode> info = readJson(dir.resolve(INFO_FILE), MAX_INFO_BYTES);
        Optional<Track> track = info.flatMap(TranscriptFetcher::chooseTrack);
        if (track.isEmpty()) {
            log.info("No transcript for video {}: no English captions", youtubeId);
            return Optional.empty();
        }
        ProcessRunner.Result downloaded = runner.run(downloadCommand(track.get()), dir, TIMEOUT, MAX_OUTPUT_BYTES);
        // yt-dlp can fail on one track and still exit 0, so the file is what counts
        Path captions = dir.resolve("video." + track.get().language() + "." + CAPTION_FORMAT);
        Optional<String> json = readText(captions, MAX_CAPTION_BYTES);
        if (json.isEmpty()) {
            return failed(youtubeId, "downloading the captions", downloaded);
        }
        Optional<String> text = TranscriptCleaner.fromJson3(json.get());
        if (text.isEmpty()) {
            log.info("No transcript for video {}: the captions have too little speech", youtubeId);
        }
        return text;
    }

    /** Step 1. The id was checked, and it only ever goes into this fixed URL (no SSRF). */
    List<String> listCommand(String youtubeId) {
        List<String> command = baseCommand();
        command.addAll(List.of("--no-playlist", "--skip-download", "--write-info-json", "--no-write-comments",
                "-o", OUTPUT_TEMPLATE, "--", YouTubeClient.WATCH_URL + youtubeId));
        return command;
    }

    /** Step 2: just the chosen track, from the info file step 1 saved (YouTube isn't asked again). */
    List<String> downloadCommand(Track track) {
        List<String> command = baseCommand();
        command.addAll(List.of("--load-info-json", INFO_FILE, "--skip-download",
                track.automatic() ? "--write-auto-subs" : "--write-subs",
                "--sub-langs", track.language(), "--sub-format", CAPTION_FORMAT, "-o", OUTPUT_TEMPLATE));
        return command;
    }

    // No config files, cache, cookies or account: every run starts the same. No plugins and no
    // remote components, so the only code yt-dlp runs is the release we checked at build time.
    // --no-warnings keeps the output small; failures are told apart by exit code and a few known
    // phrases.
    private List<String> baseCommand() {
        return new ArrayList<>(List.of(binary.toString(), "--ignore-config", "--no-cache-dir",
                "--no-plugin-dirs", "--no-remote-components", "--no-warnings",
                "--no-progress", "--socket-timeout", SOCKET_TIMEOUT_SECONDS, "--retries", RETRIES,
                "--extractor-retries", RETRIES));
    }

    /**
     * Picks one English track from yt-dlp's info: one written by a person ("en", "en-US"...) if
     * there is one, else YouTube's speech recognition in the video's own language ("en-orig").
     * Never a machine translation (its URL has "tlang"): those are poor for a quiz, and YouTube
     * refused them (HTTP 429) far more often in our tests.
     */
    static Optional<Track> chooseTrack(JsonNode info) {
        Optional<String> manual = english(info.path("subtitles"), false);
        if (manual.isPresent()) {
            return Optional.of(new Track(manual.get(), false));
        }
        return english(info.path("automatic_captions"), true).map(language -> new Track(language, true));
    }

    /** The best usable English track here; automatic ones only if they're the original speech or "en". */
    private static Optional<String> english(JsonNode tracks, boolean automatic) {
        List<String> found = new ArrayList<>();
        for (Iterator<Map.Entry<String, JsonNode>> it = tracks.fields(); it.hasNext(); ) {
            Map.Entry<String, JsonNode> entry = it.next();
            String language = entry.getKey();
            if (LANGUAGE.matcher(language).matches() && hasJson3(entry.getValue())
                    && !isTranslation(entry.getValue()) && (!automatic || language.endsWith("-orig")
                    || language.equals("en"))) {
                found.add(language);
            }
        }
        // the original speech first, then plain "en", then the rest in a fixed order
        found.sort(Comparator.<String, Boolean>comparing(l -> !l.endsWith("-orig"))
                .thenComparing(l -> !l.equals("en"))
                .thenComparing(Comparator.naturalOrder()));
        return found.stream().findFirst();
    }

    /** Whether the track is offered as json3, the only format we parse. */
    private static boolean hasJson3(JsonNode formats) {
        for (JsonNode format : formats) {
            if (CAPTION_FORMAT.equals(format.path("ext").asText())) {
                return true;
            }
        }
        return false;
    }

    /** Whether the track is YouTube's machine translation (its URL has tlang=). */
    private static boolean isTranslation(JsonNode formats) {
        for (JsonNode format : formats) {
            if (format.path("url").asText("").contains("tlang=")) {
                return true;
            }
        }
        return false;
    }

    // One line with a reason we chose, never yt-dlp's own output (it can quote URLs and pages).
    private Optional<String> failed(String youtubeId, String step, ProcessRunner.Result result) {
        String reason;
        if (result.timedOut()) {
            reason = "yt-dlp took longer than " + TIMEOUT.toSeconds() + " seconds";
        } else if (result.tooMuchOutput()) {
            reason = "yt-dlp printed too much";
        } else if (isBlocked(result.stderr())) {
            pausedUntil = clock.instant().plus(BACK_OFF);
            reason = "YouTube is refusing us (HTTP 429 or a bot check); no transcripts for "
                    + BACK_OFF.toMinutes() + " minutes";
        } else if (result.exitCode() != 0) {
            reason = "yt-dlp exited with code " + result.exitCode();
        } else {
            reason = "no caption file";
        }
        log.warn("No transcript for video {}: {} failed ({})", youtubeId, step, reason);
        return Optional.empty();
    }

    // "Sign in to confirm you're not a bot" is YouTube's other way of saying it.
    static boolean isBlocked(String stderr) {
        return stderr.contains("HTTP Error 429") || stderr.contains("Sign in to confirm");
    }

    /** The file parsed as JSON, or empty if it's missing, too big or not JSON. */
    private static Optional<JsonNode> readJson(Path file, long maxBytes) throws IOException {
        Optional<String> text = readText(file, maxBytes);
        if (text.isEmpty()) {
            return Optional.empty();
        }
        try {
            return Optional.ofNullable(MAPPER.readTree(text.get()));
        } catch (IOException e) {
            return Optional.empty();
        }
    }

    /** The file's text, or empty if it's missing or bigger than maxBytes. */
    static Optional<String> readText(Path file, long maxBytes) throws IOException {
        if (!Files.isRegularFile(file) || Files.size(file) > maxBytes) {
            return Optional.empty();
        }
        // read with a cap too, in case it grew after the size check
        try (InputStream in = Files.newInputStream(file)) {
            byte[] bytes = in.readNBytes((int) maxBytes + 1);
            return bytes.length > maxBytes ? Optional.empty() : Optional.of(new String(bytes, StandardCharsets.UTF_8));
        }
    }

    // Always runs, so captions never pile up in /tmp.
    static void deleteQuietly(Path dir) {
        if (dir == null) {
            return;
        }
        try (Stream<Path> paths = Files.walk(dir)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException e) {
                    log.warn("Couldn't delete {}", path.getFileName());
                }
            });
        } catch (IOException e) {
            log.warn("Couldn't clean up a captions folder");
        }
    }
}
