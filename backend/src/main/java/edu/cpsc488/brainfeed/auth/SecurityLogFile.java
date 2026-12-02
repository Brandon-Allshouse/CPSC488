package edu.cpsc488.brainfeed.auth;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Keeps the security log (see {@link SecurityLog}) in a file as well as the console, so admins can
 * read it on the admin page and it survives restarts (OWASP Logging Cheat Sheet: logs must be
 * stored somewhere they can be reviewed).
 *
 * <p>One event per line, with tab-separated fields:
 * {@code time event outcome user ip detail}. {@link SecurityLog#clean} has already removed tabs,
 * newlines and other control characters from every value, so user input can't add fake lines or
 * columns.
 *
 * <p>When the file passes {@code maxBytes} it's renamed to {@code security.log.1} (replacing the
 * previous one) and a new file is started, so the log can't fill the disk.
 */
public final class SecurityLogFile {

    private static final Logger log = LoggerFactory.getLogger(SecurityLogFile.class);
    private static final int FIELDS = 6;
    private static final int MAX_UTF8_BYTES_PER_CHAR = 4;
    // Upper bound for one line: SecurityLog.clean caps each text field at MAX_FIELD characters.
    // Used to read only as much of the file as we need.
    static final int MAX_LINE_BYTES = MAX_UTF8_BYTES_PER_CHAR * SecurityLog.MAX_FIELD * FIELDS;
    // A full file is renamed to this suffix, replacing the previous one.
    static final String ROTATED_SUFFIX = ".1";

    /** One line of the file. {@code user}, {@code ip} and {@code detail} are "-" when unknown. */
    public record Entry(String time, String event, String outcome, String user, String ip, String detail) {
    }

    private final Path path;
    private final long maxBytes;

    /**
     * @param path     where to write, from SECURITY_LOG_FILE; the folder is made on the first write
     * @param maxBytes size at which the file is rotated to {@code <name>.1}
     */
    public SecurityLogFile(Path path, long maxBytes) {
        this.path = path;
        this.maxBytes = maxBytes;
    }

    /**
     * Adds one event to the end of the file, creating the file and its folder if needed. A failure
     * to write is reported on the console but never thrown: a full disk mustn't stop people logging in.
     */
    public synchronized void append(String event, String outcome, String user, String ip, String detail) {
        String line = String.join("\t", Instant.now().toString(), event, outcome, user, ip, detail) + "\n";
        try {
            Path folder = path.toAbsolutePath().getParent();
            if (folder != null) {
                Files.createDirectories(folder);
            }
            rotateIfFull();
            Files.writeString(path, line, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            log.warn("Could not write to the security log file {}: {}", path, e.getMessage());
        }
    }

    /**
     * The newest {@code limit} events, newest first. Lines that don't have the expected fields
     * (e.g. edited by hand) are skipped. An empty list if nothing has been logged yet.
     */
    public synchronized List<Entry> readRecent(int limit) {
        List<Entry> entries = new ArrayList<>();
        if (limit <= 0 || !Files.exists(path)) {
            return entries;
        }
        String[] lines;
        try {
            lines = readTail((long) limit * MAX_LINE_BYTES).split("\n");
        } catch (IOException e) {
            log.warn("Could not read the security log file {}: {}", path, e.getMessage());
            return entries;
        }
        // Walk backwards from the end of the file so the newest events come first.
        for (int i = lines.length - 1; i >= 0 && entries.size() < limit; i--) {
            String[] fields = lines[i].split("\t", -1);
            if (fields.length == FIELDS) {
                entries.add(new Entry(fields[0], fields[1], fields[2], fields[3], fields[4], fields[5]));
            }
        }
        return entries;
    }

    /**
     * The last {@code maxBytes} of the file as text, starting at a whole line. Reading only the end
     * keeps an admin's page load from holding the lock (and so blocking logins) while a 5 MB file
     * is read. A line cut in half at the start is dropped, which also avoids a split UTF-8 character.
     */
    private String readTail(long maxBytes) throws IOException {
        try (SeekableByteChannel channel = Files.newByteChannel(path, StandardOpenOption.READ)) {
            long size = channel.size();
            long start = Math.max(0, size - maxBytes);
            ByteBuffer buffer = ByteBuffer.allocate((int) (size - start));
            channel.position(start);
            while (buffer.hasRemaining() && channel.read(buffer) > 0) {
                // keep reading until the buffer is full
            }
            byte[] bytes = buffer.array();
            int length = buffer.position();
            int from = 0;
            if (start > 0) {
                // We probably landed mid-line; begin after the first newline.
                while (from < length && bytes[from] != '\n') {
                    from++;
                }
                from++;
            }
            return from >= length ? "" : new String(bytes, from, length - from, StandardCharsets.UTF_8);
        }
    }

    /** Renames a full file to {@code <name>.1}, replacing the older one, so the next write starts fresh. */
    private void rotateIfFull() throws IOException {
        if (Files.exists(path) && Files.size(path) >= maxBytes) {
            Path previous = path.resolveSibling(path.getFileName() + ROTATED_SUFFIX);
            Files.move(path, previous, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
