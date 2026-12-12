package com.racpr.agent.collect;

import com.racpr.common.model.DiskUsage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Collects {@link DiskUsage} via {@link Files#getFileStore(Path)} without invoking OS commands.
 * Missing or unreadable paths are logged and skipped without throwing.
 */
public class FileStoreDiskUsageCollector implements DiskUsageCollector {

    private static final Logger log = LoggerFactory.getLogger(FileStoreDiskUsageCollector.class);

    private final List<String> paths;

    public FileStoreDiskUsageCollector(List<String> paths) {
        this.paths = paths == null ? List.of() : List.copyOf(paths);
    }

    @Override
    public List<DiskUsage> collect() {
        if (paths.isEmpty()) {
            return List.of();
        }
        List<DiskUsage> usages = new ArrayList<>(paths.size());
        for (String configuredPath : paths) {
            if (configuredPath == null || configuredPath.isBlank()) {
                log.warn("Skipping blank configured disk path");
                continue;
            }
            try {
                Path path = Path.of(configuredPath);
                if (!Files.exists(path)) {
                    log.warn("Skipping missing disk path: {}", configuredPath);
                    continue;
                }
                FileStore store = Files.getFileStore(path);
                long totalBytes = store.getTotalSpace();
                if (totalBytes <= 0) {
                    log.warn("Skipping disk path {} with non-positive totalBytes={}", configuredPath, totalBytes);
                    continue;
                }
                long unallocatedBytes = store.getUnallocatedSpace();
                long usedBytes = Math.max(0L, Math.min(totalBytes, totalBytes - unallocatedBytes));
                usages.add(new DiskUsage(configuredPath, totalBytes, usedBytes));
            } catch (InvalidPathException | IOException | SecurityException e) {
                log.warn("Failed to read disk usage for path {}: {}", configuredPath, e.getMessage());
            }
        }
        return List.copyOf(usages);
    }
}
