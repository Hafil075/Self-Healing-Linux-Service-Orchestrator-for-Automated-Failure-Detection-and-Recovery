package com.racpr.agent.os;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Executes OS commands via {@link ProcessBuilder} using an explicit argument list,
 * enforcing a timeout and capping captured output per stream.
 */
public class ProcessCommandRunner implements CommandRunner {

    public static final int DEFAULT_MAX_OUTPUT_BYTES = 64 * 1024;

    private final int maxOutputBytes;

    public ProcessCommandRunner() {
        this(DEFAULT_MAX_OUTPUT_BYTES);
    }

    public ProcessCommandRunner(int maxOutputBytes) {
        if (maxOutputBytes <= 0) {
            throw new IllegalArgumentException("maxOutputBytes must be positive");
        }
        this.maxOutputBytes = maxOutputBytes;
    }

    @Override
    public CommandOutput run(List<String> args, Duration timeout) {
        if (args == null || args.isEmpty()) {
            throw new IllegalArgumentException("args must not be null or empty");
        }
        if (timeout == null || timeout.isNegative() || timeout.isZero()) {
            throw new IllegalArgumentException("timeout must be positive");
        }

        List<String> command = List.copyOf(args);
        Process process;
        try {
            process = new ProcessBuilder(command).start();
        } catch (IOException e) {
            String message = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            return new CommandOutput(-1, "", message, false);
        }

        ByteArrayOutputStream stdoutBuf = new ByteArrayOutputStream();
        ByteArrayOutputStream stderrBuf = new ByteArrayOutputStream();

        // Drain stdout and stderr concurrently so large output cannot block the child process.
        Thread stdoutReader = Thread.startVirtualThread(() -> readCapped(process.getInputStream(), stdoutBuf));
        Thread stderrReader = Thread.startVirtualThread(() -> readCapped(process.getErrorStream(), stderrBuf));

        try {
            boolean finished = process.waitFor(timeout.toNanos(), TimeUnit.NANOSECONDS);
            if (!finished) {
                destroyProcessTree(process);
                process.waitFor(1, TimeUnit.SECONDS);
                joinQuietly(stdoutReader);
                joinQuietly(stderrReader);
                return new CommandOutput(
                        -1,
                        stdoutBuf.toString(StandardCharsets.UTF_8),
                        stderrBuf.toString(StandardCharsets.UTF_8),
                        true);
            }

            joinQuietly(stdoutReader);
            joinQuietly(stderrReader);
            return new CommandOutput(
                    process.exitValue(),
                    stdoutBuf.toString(StandardCharsets.UTF_8),
                    stderrBuf.toString(StandardCharsets.UTF_8),
                    false);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            destroyProcessTree(process);
            return new CommandOutput(-1, "", "Command execution interrupted", false);
        }
    }

    private void readCapped(InputStream stream, ByteArrayOutputStream buffer) {
        byte[] chunk = new byte[4096];
        try (InputStream in = stream) {
            int read;
            while ((read = in.read(chunk)) != -1) {
                int remaining = maxOutputBytes - buffer.size();
                if (remaining > 0) {
                    buffer.write(chunk, 0, Math.min(read, remaining));
                }
            }
        } catch (IOException ignored) {
            // Stream closed when process exits or is destroyed on timeout.
        }
    }

    private static void destroyProcessTree(Process process) {
        process.descendants().forEach(ProcessHandle::destroyForcibly);
        process.destroyForcibly();
    }

    private static void joinQuietly(Thread thread) {
        try {
            thread.join(1000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
