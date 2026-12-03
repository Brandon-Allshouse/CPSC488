package edu.cpsc488.brainfeed.study;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

// The real runner, with little shell scripts standing in for yt-dlp. Linux only, like the image
// (the tests run in the backend-tests container).
@EnabledOnOs(OS.LINUX)
class ProcessRunnerTest {

    final ProcessRunner runner = ProcessRunner.system();
    Path dir;

    @BeforeEach
    void makeDir() throws IOException {
        dir = Files.createTempDirectory("runner-test");
    }

    @AfterEach
    void deleteDir() {
        TranscriptFetcher.deleteQuietly(dir);
    }

    // Writes a shell script standing in for yt-dlp, so the runner's limits are tested on a real process.
    Path script(String body) throws IOException {
        Path file = dir.resolve("fake-yt-dlp");
        Files.writeString(file, "#!/bin/sh\n" + body + "\n");
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwx------"));
        return file;
    }

    ProcessRunner.Result run(Path program, Duration timeout, int maxBytes, String... args) throws Exception {
        List<String> command = new java.util.ArrayList<>(List.of(program.toString()));
        command.addAll(List.of(args));
        return runner.run(command, dir, timeout, maxBytes);
    }

    @Test
    void readsWhatItPrintsAndTheExitCode() throws Exception {
        ProcessRunner.Result result = run(script("echo hello; echo oops >&2; exit 3"), Duration.ofSeconds(10), 1000);
        assertEquals(3, result.exitCode());
        assertEquals("hello\n", result.stdout());
        assertEquals("oops\n", result.stderr());
        assertFalse(result.ok());
    }

    @Test
    void aStuckProgramIsKilledAtTheTimeout() throws Exception {
        long start = System.nanoTime();
        ProcessRunner.Result result = run(script("sleep 30"), Duration.ofMillis(500), 1000);
        assertTrue(result.timedOut());
        assertFalse(result.ok());
        assertTrue(Duration.ofNanos(System.nanoTime() - start).toSeconds() < 10);
    }

    @Test
    void whatItStartedIsKilledToo() throws Exception {
        // the child writes its pid, then both sleep; after the timeout neither may be running
        ProcessRunner.Result result = run(script("sleep 30 & echo $! > child.pid; wait"), Duration.ofMillis(800), 1000);
        assertTrue(result.timedOut());
        long child = Long.parseLong(Files.readString(dir.resolve("child.pid")).strip());
        Thread.sleep(300);
        assertFalse(running(child), "the child is still running");
    }

    @Test
    void anInterruptedRunLeavesNothingRunning() throws Exception {
        Path program = script("echo $$ > self.pid; sleep 30");
        java.util.concurrent.atomic.AtomicReference<Throwable> thrown = new java.util.concurrent.atomic.AtomicReference<>();
        Thread caller = Thread.ofPlatform().start(() -> {
            try {
                run(program, Duration.ofSeconds(30), 1000);
            } catch (Throwable e) {
                thrown.set(e);
            }
        });
        Path pidFile = dir.resolve("self.pid");
        for (int i = 0; i < 50 && (!Files.exists(pidFile) || Files.readString(pidFile).isBlank()); i++) {
            Thread.sleep(100);
        }
        caller.interrupt();
        caller.join(10_000);
        assertTrue(thrown.get() instanceof InterruptedException, String.valueOf(thrown.get()));
        long pid = Long.parseLong(Files.readString(pidFile).strip());
        Thread.sleep(300);
        assertFalse(running(pid), "the program is still running");
    }

    // A killed process nobody has reaped yet is a zombie ("Z"), which ProcessHandle still calls alive.
    private static boolean running(long pid) throws IOException {
        Path stat = Path.of("/proc/" + pid + "/stat");
        if (!Files.exists(stat)) {
            return false;
        }
        String text = Files.readString(stat);
        char state = text.charAt(text.lastIndexOf(')') + 2);
        return state != 'Z' && state != 'X';
    }

    @Test
    void endlessOutputIsCutOffAndTheProgramKilled() throws Exception {
        long start = System.nanoTime();
        ProcessRunner.Result result = run(script("yes"), Duration.ofSeconds(20), 64 * 1024);
        assertTrue(result.tooMuchOutput());
        assertFalse(result.ok());
        assertTrue(result.stdout().length() <= 64 * 1024);
        assertTrue(Duration.ofNanos(System.nanoTime() - start).toSeconds() < 10);
    }

    @Test
    void lotsOfStderrIsCappedButDoesNotFailTheRun() throws Exception {
        ProcessRunner.Result result = run(script("head -c 200000 /dev/zero | tr '\\0' x >&2; echo done"),
                Duration.ofSeconds(10), 1000);
        assertTrue(result.ok());
        assertEquals("done\n", result.stdout());
        assertTrue(result.stderr().length() <= ProcessRunner.STDERR_BYTES);
    }

    @Test
    void argumentsAreNeverReadByAShell() throws Exception {
        ProcessRunner.Result result = run(Path.of("/bin/echo"), Duration.ofSeconds(10), 1000,
                "$(touch hacked)", ";", "rm", "-rf", "`id`");
        assertEquals("$(touch hacked) ; rm -rf `id`\n", result.stdout());
        assertFalse(Files.exists(dir.resolve("hacked")));
    }

    @Test
    void theProgramGetsNoneOfOurEnvironment() throws Exception {
        // the tests run with TEST_DB_PASSWORD set; yt-dlp should never see secrets like it
        ProcessRunner.Result result = run(script("env"), Duration.ofSeconds(10), 10_000);
        List<String> names = result.stdout().lines().map(line -> line.substring(0, line.indexOf('='))).toList();
        assertFalse(names.contains("TEST_DB_PASSWORD"));
        assertFalse(names.contains("DB_PASSWORD"));
        assertTrue(result.stdout().contains("HOME=" + dir));
    }

    @Test
    void itRunsInTheFolderItIsGiven() throws Exception {
        assertEquals(dir.toRealPath() + "\n", run(script("pwd -P"), Duration.ofSeconds(10), 1000).stdout());
    }

    @Test
    void itCannotWaitForInput() throws Exception {
        ProcessRunner.Result result = run(script("read line; echo got:$line"), Duration.ofSeconds(10), 1000);
        assertFalse(result.timedOut());
        assertEquals("got:\n", result.stdout());
    }
}
