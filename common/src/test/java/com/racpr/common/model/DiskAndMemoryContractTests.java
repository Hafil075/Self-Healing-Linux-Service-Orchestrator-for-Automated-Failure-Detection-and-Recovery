package com.racpr.common.model;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DiskAndMemoryContractTests {

    private static final Instant NOW = Instant.parse("2026-12-12T08:00:00Z");

    @Test
    void diskUsageValidatesFieldsAndComputesUsedPercent() {
        DiskUsage usage = new DiskUsage("/var/lib/racpr-demo", 1000L, 250L);
        assertEquals("/var/lib/racpr-demo", usage.mountPoint());
        assertEquals(1000L, usage.totalBytes());
        assertEquals(250L, usage.usedBytes());
        assertEquals(25.0, usage.usedPercent(), 1e-9);

        DiskUsage zeroUsed = new DiskUsage("/", 100L, 0L);
        assertEquals(0.0, zeroUsed.usedPercent(), 1e-9);

        DiskUsage fullUsed = new DiskUsage("/", 100L, 100L);
        assertEquals(100.0, fullUsed.usedPercent(), 1e-9);

        assertThrows(IllegalArgumentException.class, () -> new DiskUsage(null, 100L, 10L));
        assertThrows(IllegalArgumentException.class, () -> new DiskUsage("  ", 100L, 10L));
        assertThrows(IllegalArgumentException.class, () -> new DiskUsage("/", 0L, 0L));
        assertThrows(IllegalArgumentException.class, () -> new DiskUsage("/", -5L, 0L));
        assertThrows(IllegalArgumentException.class, () -> new DiskUsage("/", 100L, -1L));
        assertThrows(IllegalArgumentException.class, () -> new DiskUsage("/", 100L, 101L));
    }

    @Test
    void telemetrySnapshotHandlesNullAndImmutableDisksAndOldConstructors() {
        ServiceStatus legacyService = new ServiceStatus("mysql", ActiveState.ACTIVE, "running", 0, NOW);
        assertNull(legacyService.memoryBytes());

        ServiceStatus serviceWithMemory = new ServiceStatus(
                "demo-web", ActiveState.ACTIVE, "running", 1, NOW, 67_108_864L);
        assertEquals(67_108_864L, serviceWithMemory.memoryBytes());

        TelemetrySnapshot legacySnapshot = new TelemetrySnapshot(
                "vm-1", NOW, List.of(legacyService), List.of());
        assertTrue(legacySnapshot.disks().isEmpty());
        assertThrows(UnsupportedOperationException.class,
                () -> legacySnapshot.disks().add(new DiskUsage("/", 100L, 10L)));

        TelemetrySnapshot nullDisksSnapshot = new TelemetrySnapshot(
                "vm-1", NOW, List.of(serviceWithMemory), List.of(), null);
        assertTrue(nullDisksSnapshot.disks().isEmpty());
        assertThrows(UnsupportedOperationException.class,
                () -> nullDisksSnapshot.disks().add(new DiskUsage("/", 100L, 10L)));

        List<DiskUsage> mutableDisks = new ArrayList<>();
        mutableDisks.add(new DiskUsage("/var/lib", 200L, 150L));
        TelemetrySnapshot copiedDisksSnapshot = new TelemetrySnapshot(
                "vm-1", NOW, List.of(serviceWithMemory), List.of(), mutableDisks);
        mutableDisks.clear();
        assertEquals(1, copiedDisksSnapshot.disks().size());
        assertThrows(UnsupportedOperationException.class,
                () -> copiedDisksSnapshot.disks().add(new DiskUsage("/", 100L, 10L)));
    }

    @Test
    void actionTypeAppendsCleanPathAfterOriginalConstants() {
        assertEquals(List.of(
                ActionType.WAIT,
                ActionType.DEEP_HEALTH_CHECK,
                ActionType.RESTART_SERVICE,
                ActionType.START_SERVICE,
                ActionType.CLEAN_PATH), List.of(ActionType.values()));
    }
}
