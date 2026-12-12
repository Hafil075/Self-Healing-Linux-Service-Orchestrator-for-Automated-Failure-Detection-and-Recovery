package com.racpr.agent.collect;

import com.racpr.common.model.DiskUsage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FileStoreDiskUsageCollectorTests {

    @Test
    void collectsUsageForExistingDirectoryAndSkipsNonexistentPath(@TempDir Path tempDir) {
        String existing = tempDir.toString();
        String missing = tempDir.resolve("does-not-exist-subdir").toString();

        FileStoreDiskUsageCollector collector = new FileStoreDiskUsageCollector(List.of(existing, missing));

        List<DiskUsage> usages = collector.collect();

        assertEquals(1, usages.size());
        DiskUsage usage = usages.getFirst();
        assertEquals(existing, usage.mountPoint());
        assertTrue(usage.totalBytes() > 0);
        assertTrue(usage.usedBytes() >= 0 && usage.usedBytes() <= usage.totalBytes());
        assertTrue(usage.usedPercent() >= 0.0 && usage.usedPercent() <= 100.0);
    }

    @Test
    void returnsEmptyListWhenNoPathsConfigured() {
        FileStoreDiskUsageCollector collector = new FileStoreDiskUsageCollector(List.of());
        assertTrue(collector.collect().isEmpty());
    }
}
