package com.racpr.controller.detection;

import com.racpr.common.model.ActiveState;
import com.racpr.common.model.DiskUsage;
import com.racpr.common.model.ServiceStatus;
import com.racpr.common.model.TelemetrySnapshot;
import com.racpr.controller.dependency.DependencyConfigLoader;
import com.racpr.controller.dependency.DependencyGraph;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FailureDetectorDiskPressureTest {

    private static final Instant NOW = Instant.parse("2026-12-13T10:00:00Z");

    private final DependencyGraph graph = new DependencyConfigLoader().loadFromClasspath("dependencies-arch.yml");
    private final FailureDetector detector = new FailureDetector(graph);

    @Test
    void detectsDiskPressureAtAndAboveThresholdAndIgnoresBelowOrMismatchedMounts() {
        // Below threshold (89% < 90%) -> no symptom
        assertTrue(detector.detect(snapshotWithDisk("/var/lib/racpr-demo", 1000L, 890L)).isEmpty());

        // Equal to threshold (90% == 90%) -> DISK_PRESSURE emitted
        List<Symptom> equalSymptoms = detector.detect(snapshotWithDisk("/var/lib/racpr-demo", 1000L, 900L));
        assertEquals(1, equalSymptoms.size());
        assertEquals(SymptomType.DISK_PRESSURE, equalSymptoms.getFirst().type());
        assertEquals("demo-web", equalSymptoms.getFirst().serviceName());
        assertEquals("website", equalSymptoms.getFirst().healthTarget());

        // Above threshold (95% > 90%) -> DISK_PRESSURE emitted
        List<Symptom> aboveSymptoms = detector.detect(snapshotWithDisk("/var/lib/racpr-demo", 1000L, 950L));
        assertEquals(1, aboveSymptoms.size());
        assertEquals(SymptomType.DISK_PRESSURE, aboveSymptoms.getFirst().type());

        // No matching mountPoint -> no symptom
        assertTrue(detector.detect(snapshotWithDisk("/var/log", 1000L, 990L)).isEmpty());

        // Trailing-slash mismatch is NOT an exact match -> no symptom
        assertTrue(detector.detect(snapshotWithDisk("/var/lib/racpr-demo/", 1000L, 990L)).isEmpty());
    }

    private TelemetrySnapshot snapshotWithDisk(String mountPoint, long total, long used) {
        return new TelemetrySnapshot(
                "vm-1",
                NOW,
                List.of(
                        new ServiceStatus("demo-web", ActiveState.ACTIVE, "running", 0, NOW),
                        new ServiceStatus("racpr-mariadb", ActiveState.ACTIVE, "running", 0, NOW)),
                List.of(),
                List.of(new DiskUsage(mountPoint, total, used)));
    }
}
