package edu.cpsc488.brainfeed.study;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Runs a program with a hard time limit and a cap on what we read from it. Used for yt-dlp
 * ({@link TranscriptFetcher}); an interface so tests can swap in a fake.
 */
interface ProcessRunner {

    /**
     * What the program did. stderr is only the first few KB, for telling failures apart; it's
     * never logged as is. timedOut and tooMuchOutput mean we killed it.
     */
    record Result(int exitCode, String stdout, String stderr, boolean timedOut, boolean tooMuchOutput) {
        /** Exited with 0 on its own, without us killing it. */
        boolean ok() {
            return exitCode == 0 && !timedOut && !tooMuchOutput;
        }
    }

    /** Runs the command in workDir, killing it after timeout or once stdout passes maxOutputBytes. */
    Result run(List<String> command, Path workDir, Duration timeout, int maxOutputBytes)
            throws IOException, InterruptedException;

    /**
     * The real one. The command is a list of arguments, never a shell line, so nothing in it can
     * be read as shell syntax. The environment is emptied except for PATH, HOME (the work dir, so
     * the program finds no config or cookies of ours) and the locale.
     */
    static ProcessRunner system() {
        return (command, workDir, timeout, maxOutputBytes) -> {
            ProcessBuilder builder = new ProcessBuilder(command).directory(workDir.toFile());
            Map<String, String> env = builder.environment();
            env.clear();
            env.put("PATH", SAFE_PATH);
            env.put("HOME", workDir.toString());
            env.put("LANG", LOCALE);
            Process process = builder.start();
            try {
                return collect(process, timeout, maxOutputBytes);
            } finally {
                // Whatever happened in there (a timeout, an interrupt, a bug in our reader), the
                // program is never left running.
                if (process.isAlive()) {
                    kill(process);
                }
            }
        };
    }

    /** Reads the program's output while it runs, and kills it once it's past the timeout. */
    private static Result collect(Process process, Duration timeout, int maxOutputBytes) throws IOException,
            InterruptedException {
        // nothing to send it, so it can never sit waiting for input
        process.getOutputStream().close();
        AtomicBoolean tooMuch = new AtomicBoolean();
        CappedReader stdout = new CappedReader(process.getInputStream(), maxOutputBytes, tooMuch, process);
        CappedReader stderr = new CappedReader(process.getErrorStream(), STDERR_BYTES, null, process);
        Thread.ofVirtual().start(stdout);
        Thread.ofVirtual().start(stderr);
        boolean finished = process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS);
        if (!finished) {
            kill(process);
        }
        // the readers stop once the pipes close, which kill() makes happen
        process.waitFor(WIND_DOWN.toMillis(), TimeUnit.MILLISECONDS);
        return new Result(finished ? process.exitValue() : -1, stdout.text(), stderr.text(), !finished,
                tooMuch.get());
    }

    // Enough to see "HTTP Error 429" or "no subtitles", not enough to fill memory.
    int STDERR_BYTES = 16 * 1024;
    // How long to wait for a killed program to exit and for the readers to drain its pipes.
    Duration WIND_DOWN = Duration.ofSeconds(2);
    // Only the system folders, so a program can't be swapped in through a writable directory.
    String SAFE_PATH = "/usr/bin:/bin";
    String LOCALE = "C.UTF-8";
    int READ_BUFFER_BYTES = 8192;

    /** Kills the program and anything it started, so nothing is left running after a timeout. */
    static void kill(Process process) {
        process.descendants().forEach(ProcessHandle::destroyForcibly);
        process.destroyForcibly();
    }

    /**
     * Reads a stream to the end, keeping at most max bytes. With a flag, going over the cap kills
     * the program (stdout: a runaway program); without, the rest is read and dropped (stderr).
     */
    final class CappedReader implements Runnable {
        private final InputStream in;
        private final int max;
        private final AtomicBoolean overFlag;
        private final Process process;
        private final ByteArrayOutputStream kept = new ByteArrayOutputStream();
        private volatile boolean done;

        /** overFlag is null for stderr, where going over the cap only drops the rest. */
        CappedReader(InputStream in, int max, AtomicBoolean overFlag, Process process) {
            this.in = in;
            this.max = max;
            this.overFlag = overFlag;
            this.process = process;
        }

        /** Reads until the stream ends, the cap is hit, or the pipe closes because the program was killed. */
        @Override
        public void run() {
            byte[] buffer = new byte[READ_BUFFER_BYTES];
            try (in) {
                int read;
                while ((read = in.read(buffer)) >= 0) {
                    int room = max - kept.size();
                    if (read > room) {
                        kept.write(buffer, 0, Math.max(room, 0));
                        if (overFlag != null) {
                            overFlag.set(true);
                            kill(process);
                            return;
                        }
                    } else {
                        kept.write(buffer, 0, read);
                    }
                }
            } catch (IOException e) {
                // the pipe closed because the process was killed; what we have is enough
            } finally {
                done = true;
                synchronized (this) {
                    notifyAll();
                }
            }
        }

        /** What was read, waiting a moment for the reader to finish if it hasn't yet. */
        String text() throws InterruptedException {
            synchronized (this) {
                long until = System.nanoTime() + WIND_DOWN.toNanos();
                while (!done && System.nanoTime() < until) {
                    wait(100);
                }
            }
            synchronized (kept) {
                return kept.toString(StandardCharsets.UTF_8);
            }
        }
    }
}
