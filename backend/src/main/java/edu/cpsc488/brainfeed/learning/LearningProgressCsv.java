package edu.cpsc488.brainfeed.learning;

import edu.cpsc488.brainfeed.feed.YouTubeClient;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.List;

/** The user's whole Study notebook as a UTF-8 CSV, whatever filters the page has on. */
public final class LearningProgressCsv {

    static final List<String> HEADER = List.of("Video ID", "Title", "Creator", "Status",
            "Completed at (UTC offset)", "Last reviewed at (UTC offset)",
            "Review due at (UTC offset)", "Due for review", "Watch URL");

    /** Static helpers only. */
    private LearningProgressCsv() {
    }

    /** The CSV download as bytes. The export is small, so it's built in memory. */
    public static byte[] encode(LearningProgressService.Snapshot snapshot) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (Writer writer = new OutputStreamWriter(bytes, StandardCharsets.UTF_8)) {
            write(writer, snapshot);
        } catch (IOException exception) {
            throw new IllegalStateException("Could not create learning progress download.", exception);
        }
        return bytes.toByteArray();
    }

    /** Takes a Writer so tests can check quoting, Unicode and a failing write without a real file. */
    static void write(Writer writer, LearningProgressService.Snapshot snapshot) throws IOException {
        writer.write('\ufeff'); // Makes Excel recognize the UTF-8 encoding.
        writeRow(writer, HEADER);
        for (LearningProgressService.Item item : snapshot.items()) {
            LearningProgress progress = item.progress();
            writeRow(writer, List.of(progress.youtubeId(), progress.title(), progress.creator(), progress.status(),
                    progress.completedAt() == null ? "" : progress.completedAt().toString(),
                    progress.reviewedAt() == null ? "" : progress.reviewedAt().toString(),
                    item.reviewDueAt() == null ? "" : item.reviewDueAt().toString(),
                    Boolean.toString(item.dueForReview()), YouTubeClient.WATCH_URL + progress.youtubeId()));
        }
    }

    /** One CSV line, ending in CRLF as RFC 4180 asks. */
    private static void writeRow(Writer writer, List<String> cells) throws IOException {
        for (int index = 0; index < cells.size(); index++) {
            if (index != 0) {
                writer.write(',');
            }
            writer.write(cell(cells.get(index)));
        }
        writer.write("\r\n");
    }

    /**
     * Every cell is quoted. One starting with = + - @ (even after spaces) or a tab or line break
     * gets a leading apostrophe, so spreadsheets don't run it as a formula (OWASP CSV injection).
     */
    static String cell(String value) {
        String safe = value == null ? "" : value;
        String leading = safe.stripLeading();
        if ((!leading.isEmpty() && "=+-@".indexOf(leading.charAt(0)) >= 0)
                || (!safe.isEmpty() && "\t\r\n".indexOf(safe.charAt(0)) >= 0)) {
            safe = "'" + safe;
        }
        return "\"" + safe.replace("\"", "\"\"") + "\"";
    }
}
