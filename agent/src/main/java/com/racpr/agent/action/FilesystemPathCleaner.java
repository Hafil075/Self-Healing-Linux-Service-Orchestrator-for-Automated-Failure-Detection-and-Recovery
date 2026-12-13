package com.racpr.agent.action;

import com.racpr.agent.config.AgentProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Safely deletes old, glob-matching direct regular files inside a configured, non-symlinked directory.
 */
public class FilesystemPathCleaner implements PathCleaner {

    private static final Logger log = LoggerFactory.getLogger(FilesystemPathCleaner.class);
    private static final int MAX_SAMPLE_NAMES = 10;

    private final Map<String, AgentProperties.CleanPathConfig> configs;
    private final Clock clock;

    public FilesystemPathCleaner(Map<String, AgentProperties.CleanPathConfig> configs, Clock clock) {
        this.configs = configs == null ? Map.of() : Map.copyOf(new LinkedHashMap<>(configs));
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    @Override
    public CleanResult clean(String service, boolean dryRun) {
        if (service == null || service.isBlank()) {
            return CleanResult.failure("service must not be blank");
        }
        AgentProperties.CleanPathConfig config = configs.get(service);
        if (config == null || config.getDirectory() == null || config.getDirectory().isBlank()) {
            return CleanResult.failure("No clean-paths configuration for service: " + service);
        }

        Path configuredDir;
        try {
            configuredDir = Path.of(config.getDirectory()).normalize();
        } catch (InvalidPathException e) {
            return CleanResult.failure("Invalid configured directory for service " + service + ": " + e.getMessage());
        }

        if (!Files.exists(configuredDir, LinkOption.NOFOLLOW_LINKS)) {
            return CleanResult.failure("Configured directory does not exist: " + configuredDir);
        }
        if (Files.isSymbolicLink(configuredDir) || !Files.isDirectory(configuredDir, LinkOption.NOFOLLOW_LINKS)) {
            return CleanResult.failure("Configured path is not a real directory (symlinks refused): " + configuredDir);
        }

        Path realDir;
        try {
            realDir = configuredDir.toRealPath();
        } catch (IOException | SecurityException e) {
            return CleanResult.failure("Failed to resolve directory real path " + configuredDir + ": " + e.getMessage());
        }

        if (!realDir.equals(configuredDir)) {
            return CleanResult.failure(
                    "Configured directory real path differs from configured path (symlinked directory refused): "
                            + configuredDir);
        }

        PathMatcher matcher;
        try {
            matcher = realDir.getFileSystem().getPathMatcher("glob:" + config.getPattern());
        } catch (IllegalArgumentException e) {
            return CleanResult.failure("Invalid glob pattern for service " + service + ": " + e.getMessage());
        }

        Instant cutoff = clock.instant().minus(Duration.ofMinutes(config.getMinAgeMinutes()));
        int maxFiles = config.getMaxFiles();

        int deleted = 0;
        int skippedRecent = 0;
        int skippedNotRegular = 0;
        int skippedNoMatch = 0;
        long bytesFreed = 0L;
        List<String> sampleNames = new ArrayList<>();

        try (DirectoryStream<Path> stream = Files.newDirectoryStream(realDir)) {
            for (Path child : stream) {
                if (child.getParent() == null || !child.getParent().equals(realDir)) {
                    skippedNotRegular++;
                    continue;
                }
                if (!Files.isRegularFile(child, LinkOption.NOFOLLOW_LINKS)) {
                    skippedNotRegular++;
                    continue;
                }
                if (!matcher.matches(child.getFileName())) {
                    skippedNoMatch++;
                    continue;
                }

                BasicFileAttributes attrs = Files.readAttributes(
                        child, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                if (!attrs.isRegularFile() || attrs.isSymbolicLink()) {
                    skippedNotRegular++;
                    continue;
                }
                if (!attrs.lastModifiedTime().toInstant().isBefore(cutoff)) {
                    skippedRecent++;
                    continue;
                }

                if (deleted >= maxFiles) {
                    break;
                }

                long fileSize = attrs.size();
                if (!dryRun) {
                    Files.delete(child);
                }
                deleted++;
                bytesFreed += fileSize;
                if (sampleNames.size() < MAX_SAMPLE_NAMES) {
                    sampleNames.add(child.getFileName().toString());
                }
            }
        } catch (IOException | SecurityException e) {
            log.warn("Error cleaning directory {} for service {}: {}", realDir, service, e.getMessage());
            return CleanResult.failure("Failed to clean directory " + realDir + ": " + e.getMessage());
        }

        return CleanResult.success(deleted, skippedRecent, skippedNotRegular, skippedNoMatch, bytesFreed, sampleNames);
    }
}
