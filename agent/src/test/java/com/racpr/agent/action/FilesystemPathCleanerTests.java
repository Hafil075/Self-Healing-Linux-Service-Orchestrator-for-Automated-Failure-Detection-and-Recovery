package com.racpr.agent.action;

import com.racpr.agent.config.AgentProperties;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FilesystemPathCleanerTests {

    private static final Instant NOW = Instant.parse("2026-12-12T14:00:00Z");
    private static final Clock FIXED_CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    @Test
    void deletesOnlyOldMatchingDirectRegularFilesAndPreservesSubdirectories(@TempDir Path tempDir) throws IOException {
        Path cleanDir = Files.createDirectory(tempDir.resolve("apache2-logs"));

        Path oldLog1 = writeWithAge(cleanDir.resolve("access.log"), "old1\n", Duration.ofMinutes(120));
        Path oldLog2 = writeWithAge(cleanDir.resolve("error.log"), "old22\n", Duration.ofMinutes(90));
        Path recentLog = writeWithAge(cleanDir.resolve("current.log"), "recent\n", Duration.ofMinutes(10));
        Path nonMatching = writeWithAge(cleanDir.resolve("keep.txt"), "text\n", Duration.ofMinutes(180));

        Path subDir = Files.createDirectory(cleanDir.resolve("archive"));
        Path nestedOldLog = writeWithAge(subDir.resolve("nested.log"), "nested\n", Duration.ofMinutes(240));

        FilesystemPathCleaner cleaner = new FilesystemPathCleaner(
                Map.of("apache2", config(cleanDir.toString(), "*.log", 60, 500)),
                FIXED_CLOCK);

        CleanResult result = cleaner.clean("apache2", false);

        assertTrue(result.success());
        assertEquals(2, result.deleted());
        assertEquals(1, result.skippedRecent());
        assertEquals(1, result.skippedNotRegular());
        assertEquals(1, result.skippedNoMatch());
        assertEquals(11L, result.bytesFreed());
        assertEquals(2, result.sampleNames().size());

        assertFalse(Files.exists(oldLog1));
        assertFalse(Files.exists(oldLog2));
        assertTrue(Files.exists(recentLog));
        assertTrue(Files.exists(nonMatching));
        assertTrue(Files.isDirectory(subDir));
        assertTrue(Files.exists(nestedOldLog));
    }

    @Test
    void doesNotFollowSymlinkInsideDirectoryAndLeavesTargetIntact(@TempDir Path tempDir) throws IOException {
        Path cleanDir = Files.createDirectory(tempDir.resolve("service-logs"));
        Path outsideDir = Files.createDirectory(tempDir.resolve("outside"));
        Path outsideTarget = writeWithAge(outsideDir.resolve("secret.log"), "do-not-delete", Duration.ofMinutes(240));
        Path symlinkInside = cleanDir.resolve("link.log");

        try {
            Files.createSymbolicLink(symlinkInside, outsideTarget);
        } catch (UnsupportedOperationException | IOException | SecurityException e) {
            Assumptions.assumeTrue(false, "OS/filesystem cannot create symlinks: " + e.getMessage());
            return;
        }
        Files.setLastModifiedTime(symlinkInside, FileTime.from(NOW.minus(Duration.ofMinutes(240))));

        FilesystemPathCleaner cleaner = new FilesystemPathCleaner(
                Map.of("apache2", config(cleanDir.toString(), "*.log", 60, 500)),
                FIXED_CLOCK);

        CleanResult result = cleaner.clean("apache2", false);

        assertTrue(result.success());
        assertEquals(0, result.deleted());
        assertEquals(1, result.skippedNotRegular());
        assertTrue(Files.isSymbolicLink(symlinkInside));
        assertTrue(Files.exists(outsideTarget));
        assertEquals("do-not-delete", Files.readString(outsideTarget, StandardCharsets.UTF_8));
    }

    @Test
    void refusesSymlinkedTargetDirectoryWithoutTouchingAnything(@TempDir Path tempDir) throws IOException {
        Path realTargetDir = Files.createDirectory(tempDir.resolve("real-target"));
        Path oldLog = writeWithAge(realTargetDir.resolve("old.log"), "keep-me", Duration.ofMinutes(240));
        Path symlinkDir = tempDir.resolve("symlink-dir");

        try {
            Files.createSymbolicLink(symlinkDir, realTargetDir);
        } catch (UnsupportedOperationException | IOException | SecurityException e) {
            Assumptions.assumeTrue(false, "OS/filesystem cannot create symlinks: " + e.getMessage());
            return;
        }

        FilesystemPathCleaner cleaner = new FilesystemPathCleaner(
                Map.of("apache2", config(symlinkDir.toString(), "*.log", 60, 500)),
                FIXED_CLOCK);

        CleanResult result = cleaner.clean("apache2", false);

        assertFalse(result.success());
        assertEquals(0, result.deleted());
        assertTrue(Files.exists(oldLog));
    }

    @Test
    void respectsMaxFilesCapAndDryRunAndHandlesEmptyOrMissingDirectory(@TempDir Path tempDir) throws IOException {
        Path cappedDir = Files.createDirectory(tempDir.resolve("capped"));
        writeWithAge(cappedDir.resolve("a.log"), "1111", Duration.ofMinutes(120));
        writeWithAge(cappedDir.resolve("b.log"), "2222", Duration.ofMinutes(120));
        writeWithAge(cappedDir.resolve("c.log"), "3333", Duration.ofMinutes(120));

        FilesystemPathCleaner dryCleaner = new FilesystemPathCleaner(
                Map.of("apache2", config(cappedDir.toString(), "*.log", 60, 2)),
                FIXED_CLOCK);

        CleanResult dryResult = dryCleaner.clean("apache2", true);
        assertTrue(dryResult.success());
        assertEquals(2, dryResult.deleted());
        assertEquals(8L, dryResult.bytesFreed());
        assertTrue(Files.exists(cappedDir.resolve("a.log")));
        assertTrue(Files.exists(cappedDir.resolve("b.log")));
        assertTrue(Files.exists(cappedDir.resolve("c.log")));

        CleanResult realResult = dryCleaner.clean("apache2", false);
        assertTrue(realResult.success());
        assertEquals(2, realResult.deleted());
        long remaining = Files.list(cappedDir).count();
        assertEquals(1, remaining);

        Path emptyDir = Files.createDirectory(tempDir.resolve("empty"));
        FilesystemPathCleaner emptyCleaner = new FilesystemPathCleaner(
                Map.of("apache2", config(emptyDir.toString(), "*.log", 60, 500)),
                FIXED_CLOCK);
        CleanResult emptyResult = emptyCleaner.clean("apache2", false);
        assertTrue(emptyResult.success());
        assertEquals(0, emptyResult.deleted());

        Path missingDir = tempDir.resolve("does-not-exist");
        FilesystemPathCleaner missingCleaner = new FilesystemPathCleaner(
                Map.of("apache2", config(missingDir.toString(), "*.log", 60, 500)),
                FIXED_CLOCK);
        CleanResult missingResult = missingCleaner.clean("apache2", false);
        assertFalse(missingResult.success());
    }

    private static Path writeWithAge(Path file, String content, Duration age) throws IOException {
        Files.writeString(file, content, StandardCharsets.UTF_8);
        Files.setLastModifiedTime(file, FileTime.from(NOW.minus(age)));
        return file;
    }

    private static AgentProperties.CleanPathConfig config(
            String directory, String pattern, int minAgeMinutes, int maxFiles) {
        AgentProperties.CleanPathConfig cfg = new AgentProperties.CleanPathConfig();
        cfg.setDirectory(directory);
        cfg.setPattern(pattern);
        cfg.setMinAgeMinutes(minAgeMinutes);
        cfg.setMaxFiles(maxFiles);
        return cfg;
    }
}
