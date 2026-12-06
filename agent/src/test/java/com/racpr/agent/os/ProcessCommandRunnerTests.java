package com.racpr.agent.os;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProcessCommandRunnerTests {

    @Test
    void runsArgumentListAndCapturesStdout() {
        ProcessCommandRunner runner = new ProcessCommandRunner();

        CommandOutput output = runner.run(helperCommand("echo"), Duration.ofSeconds(5));

        assertFalse(output.timedOut());
        assertEquals(0, output.exitCode());
        assertTrue(output.stdout().contains("racpr-ok"));
    }

    @Test
    void killsProcessWhenTimeoutIsExceeded() {
        ProcessCommandRunner runner = new ProcessCommandRunner();

        CommandOutput output = runner.run(helperCommand("sleep"), Duration.ofMillis(150));

        assertTrue(output.timedOut());
        assertEquals(-1, output.exitCode());
    }

    @Test
    void capsCapturedOutputSizePerStream() {
        int capBytes = 256;
        ProcessCommandRunner runner = new ProcessCommandRunner(capBytes);

        CommandOutput output = runner.run(helperCommand("flood"), Duration.ofSeconds(5));

        assertFalse(output.timedOut());
        assertEquals(0, output.exitCode());
        assertEquals(capBytes, output.stdout().length());
        assertEquals(capBytes, output.stderr().length());
    }

    private static List<String> helperCommand(String mode) {
        String javaBin = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String classpath = System.getProperty("java.class.path");
        return List.of(javaBin, "-cp", classpath, HelperMain.class.getName(), mode);
    }

    /**
     * Cross-platform child process fixture invoked via the current JDK executable.
     */
    public static final class HelperMain {
        public static void main(String[] args) throws InterruptedException {
            String mode = args.length > 0 ? args[0] : "echo";
            switch (mode) {
                case "echo" -> System.out.println("racpr-ok");
                case "sleep" -> Thread.sleep(10_000);
                case "flood" -> {
                    String payload = "A".repeat(4096);
                    for (int i = 0; i < 10; i++) {
                        System.out.print(payload);
                        System.err.print(payload);
                    }
                    System.out.flush();
                    System.err.flush();
                }
                default -> System.exit(2);
            }
        }
    }
}
