package edu.cpsc488.brainfeed.study;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

// A fake yt-dlp: it writes the files the real one would, from the fixtures. No network.
class TranscriptFetcherTest {

    static final Path BINARY = Path.of("/opt/yt-dlp/yt-dlp_linux");
    static final String VIDEO = "JdCgu1sOPDo";

    /** Plays yt-dlp: step 1 writes infoFixture, step 2 writes captionFixture for the chosen language. */
    static class FakeYtDlp implements ProcessRunner {
        String infoFixture = "info-auto-english.json";
        String captionFixture = "auto-captions.json3";
        Result listResult = new Result(0, "", "", false, false);
        Result downloadResult = new Result(0, "", "", false, false);
        List<List<String>> commands = new ArrayList<>();
        List<Path> dirs = new ArrayList<>();
        List<Duration> timeouts = new ArrayList<>();
        byte[] captionBytes = null;

        @Override
        public Result run(List<String> command, Path workDir, Duration timeout, int maxOutputBytes) throws IOException {
            commands.add(command);
            dirs.add(workDir);
            timeouts.add(timeout);
            if (command.contains("--write-info-json")) {
                if (listResult.ok()) {
                    Files.writeString(workDir.resolve("video.info.json"), TranscriptCleanerTest.fixture(infoFixture));
                }
                return listResult;
            }
            String language = command.get(command.indexOf("--sub-langs") + 1);
            if (downloadResult.ok()) {
                byte[] bytes = captionBytes != null ? captionBytes
                        : TranscriptCleanerTest.fixture(captionFixture).getBytes(StandardCharsets.UTF_8);
                Files.write(workDir.resolve("video." + language + ".json3"), bytes);
            }
            return downloadResult;
        }
    }

    final FakeYtDlp ytDlp = new FakeYtDlp();
    final StudyGeneratorTest.FakeClock clock = new StudyGeneratorTest.FakeClock();
    final TranscriptFetcher fetcher = new TranscriptFetcher(BINARY, ytDlp, clock);

    @Test
    void getsTheCleanedTranscript() {
        String text = fetcher.transcript(VIDEO).orElseThrow();
        assertTrue(text.startsWith("hey econ students today we talk about economies of scale"));
        assertEquals(2, ytDlp.commands.size());
    }

    @Test
    void onlyEverUsesTheFixedWatchUrlAfterDashDash() {
        fetcher.transcript(VIDEO);
        List<String> list = ytDlp.commands.get(0);
        assertEquals(BINARY.toString(), list.get(0));
        int dashes = list.indexOf("--");
        assertEquals(list.size() - 2, dashes);
        assertEquals("https://www.youtube.com/watch?v=" + VIDEO, list.getLast());
        // no cookies, no config files, no cache
        assertTrue(list.contains("--ignore-config"));
        assertTrue(list.contains("--no-cache-dir"));
        // and no code from anywhere but the checked release, on both runs
        for (List<String> command : ytDlp.commands) {
            assertTrue(command.contains("--no-plugin-dirs"));
            assertTrue(command.contains("--no-remote-components"));
        }
        assertTrue(ytDlp.commands.stream().flatMap(List::stream).noneMatch(arg -> arg.contains("cookies")));
    }

    @Test
    void theSecondRunDownloadsOneTrackWithoutAskingYouTubeAgain() {
        fetcher.transcript(VIDEO);
        List<String> download = ytDlp.commands.get(1);
        assertTrue(download.contains("--load-info-json"));
        assertEquals("en-orig", download.get(download.indexOf("--sub-langs") + 1));
        assertTrue(download.contains("--write-auto-subs"));
        assertFalse(download.stream().anyMatch(arg -> arg.contains("youtube.com")));
    }

    @Test
    void badIdsNeverRunAnything() {
        for (String bad : List.of("", "short", "JdCgu1sOPDo1", "../../etc/pa", "--exec=rm -r", "JdCgu1sOPD;",
                "https://evil.example/watch?v=JdCgu1sOPDo", "JdCgu1 sOPD")) {
            assertTrue(fetcher.transcript(bad).isEmpty(), bad);
        }
        assertTrue(fetcher.transcript(null).isEmpty());
        assertEquals(0, ytDlp.commands.size());
    }

    @Test
    void theTempFolderIsAlwaysDeleted() {
        fetcher.transcript(VIDEO);
        ytDlp.downloadResult = new ProcessRunner.Result(1, "", "ERROR: boom", false, false);
        fetcher.transcript(VIDEO);
        assertEquals(4, ytDlp.dirs.size());
        for (Path dir : ytDlp.dirs) {
            assertFalse(Files.exists(dir), dir + " is still there");
        }
    }

    @Test
    void aFailedRunGivesNoTranscriptSoTheDescriptionIsUsed() {
        ytDlp.listResult = new ProcessRunner.Result(1, "", "ERROR: [youtube] Video unavailable", false, false);
        assertTrue(fetcher.transcript(VIDEO).isEmpty());
        // nothing to download after a failed listing
        assertEquals(1, ytDlp.commands.size());
    }

    @Test
    void aTimeoutGivesNoTranscript() {
        ytDlp.listResult = new ProcessRunner.Result(-1, "", "", true, false);
        assertTrue(fetcher.transcript(VIDEO).isEmpty());
        assertEquals(TranscriptFetcher.TIMEOUT, ytDlp.timeouts.get(0));
    }

    @Test
    void aFailedDownloadGivesNoTranscript() {
        ytDlp.downloadResult = new ProcessRunner.Result(1, "", "ERROR: Unable to download video subtitles", false, false);
        assertTrue(fetcher.transcript(VIDEO).isEmpty());
    }

    @Test
    void aCaptionFileOverTheCapIsIgnored() {
        ytDlp.captionBytes = new byte[(int) TranscriptFetcher.MAX_CAPTION_BYTES + 1];
        assertTrue(fetcher.transcript(VIDEO).isEmpty());
    }

    @Test
    void afterYouTubeSaysTooManyRequestsItWaitsAnHour() {
        ytDlp.downloadResult = new ProcessRunner.Result(1, "",
                "ERROR: Unable to download video subtitles for 'en': HTTP Error 429: Too Many Requests", false, false);
        assertTrue(fetcher.transcript(VIDEO).isEmpty());
        assertEquals(2, ytDlp.commands.size());

        ytDlp.downloadResult = new ProcessRunner.Result(0, "", "", false, false);
        clock.now = clock.now.plus(Duration.ofMinutes(59));
        assertTrue(fetcher.transcript(VIDEO).isEmpty());
        // didn't even try
        assertEquals(2, ytDlp.commands.size());

        clock.now = clock.now.plus(Duration.ofMinutes(2));
        assertTrue(fetcher.transcript(VIDEO).isPresent());
    }

    @Test
    void aBotCheckAlsoBacksOff() {
        ytDlp.listResult = new ProcessRunner.Result(1, "", "ERROR: Sign in to confirm you're not a bot", false, false);
        fetcher.transcript(VIDEO);
        fetcher.transcript(VIDEO);
        assertEquals(1, ytDlp.commands.size());
    }

    @Test
    void musicOnlyCaptionsGiveNoTranscript() {
        ytDlp.captionFixture = "music-only.json3";
        assertTrue(fetcher.transcript(VIDEO).isEmpty());
    }

    @Test
    void aVideoWithOnlyATranslationGetsNoTranscriptAndNoDownload() {
        ytDlp.infoFixture = "info-translation-only.json";
        assertTrue(fetcher.transcript(VIDEO).isEmpty());
        assertEquals(1, ytDlp.commands.size());
    }

    @Test
    void picksCaptionsWrittenByAPersonFirst() throws IOException {
        Optional<TranscriptFetcher.Track> track = TranscriptFetcher.chooseTrack(info("info-manual-and-auto.json"));
        assertEquals(Optional.of(new TranscriptFetcher.Track("en", false)), track);
    }

    @Test
    void elsePicksTheOriginalSpeechRecognition() throws IOException {
        assertEquals(Optional.of(new TranscriptFetcher.Track("en-orig", true)),
                TranscriptFetcher.chooseTrack(info("info-auto-english.json")));
    }

    @Test
    void neverPicksAMachineTranslation() throws IOException {
        assertTrue(TranscriptFetcher.chooseTrack(info("info-translation-only.json")).isEmpty());
    }

    @Test
    void oddTrackNamesAreNeverPassedToYtDlp() throws IOException {
        // --sub-langs reads its value as a regex, and these came from YouTube
        assertTrue(TranscriptFetcher.chooseTrack(info("info-sneaky-language.json")).isEmpty());
        assertTrue(TranscriptFetcher.chooseTrack(new ObjectMapper().readTree("{}")).isEmpty());
    }

    @Test
    void readTextRefusesBigOrMissingFiles() throws IOException {
        Path dir = Files.createTempDirectory("transcript-test");
        try {
            Path file = dir.resolve("a.json3");
            Files.writeString(file, "12345");
            assertEquals(Optional.of("12345"), TranscriptFetcher.readText(file, 5));
            assertTrue(TranscriptFetcher.readText(file, 4).isEmpty());
            assertTrue(TranscriptFetcher.readText(dir.resolve("missing.json3"), 5).isEmpty());
        } finally {
            TranscriptFetcher.deleteQuietly(dir);
        }
        assertFalse(Files.exists(dir));
    }

    private static com.fasterxml.jackson.databind.JsonNode info(String fixture) throws IOException {
        return new ObjectMapper().readTree(TranscriptCleanerTest.fixture(fixture));
    }
}
