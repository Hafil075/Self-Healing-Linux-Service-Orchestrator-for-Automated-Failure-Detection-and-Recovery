package com.racpr.common.model;

/**
 * Filesystem capacity measurement for a configured mount point or directory path.
 */
public record DiskUsage(
        String mountPoint,
        long totalBytes,
        long usedBytes) {

    public DiskUsage {
        if (mountPoint == null || mountPoint.isBlank()) {
            throw new IllegalArgumentException("mountPoint must not be blank");
        }
        if (totalBytes <= 0) {
            throw new IllegalArgumentException("totalBytes must be positive");
        }
        if (usedBytes < 0 || usedBytes > totalBytes) {
            throw new IllegalArgumentException("usedBytes must be between 0 and totalBytes");
        }
    }

    public double usedPercent() {
        return (usedBytes * 100.0) / totalBytes;
    }
}
