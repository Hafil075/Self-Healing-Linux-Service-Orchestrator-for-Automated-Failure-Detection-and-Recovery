package com.racpr.controller.diagnosis;

import com.racpr.common.model.ActionType;
import com.racpr.common.model.ActiveState;
import com.racpr.common.model.DiskUsage;
import com.racpr.common.model.HealthCheckResult;
import com.racpr.common.model.ServiceStatus;
import com.racpr.common.model.TelemetrySnapshot;
import com.racpr.controller.config.PolicyProperties;
import com.racpr.controller.dependency.DependencyConfigLoader;
import com.racpr.controller.dependency.DependencyGraph;
import com.racpr.controller.detection.FailureDetector;
import com.racpr.controller.incident.InMemoryIncidentStore;
import com.racpr.controller.incident.Incident;
import com.racpr.controller.incident.IncidentService;
import com.racpr.controller.policy.ActionCandidate;
import com.racpr.controller.policy.IncidentContext;
import com.racpr.controller.risk.ActionCandidateGenerator;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DiagnosisFailureClassAndCandidateTest {

    private static final Instant NOW = Instant.parse("2026-12-13T10:30:00Z");

    private final DependencyGraph archGraph = new DependencyConfigLoader().loadFromClasspath("dependencies-arch.yml");
    private final DiagnosisEngine engine = new DiagnosisEngine();
    private final ActionCandidateGenerator candidateGenerator = new ActionCandidateGenerator();

    @Test
    void enforcesRulePrecedenceDependencyDownBeatsCrashBeatsDiskBeatsHang() {
        // 1. Dependency down beats disk pressure on dependent service
        TelemetrySnapshot depDownAndDisk = new TelemetrySnapshot(
                "vm-1",
                NOW,
                List.of(
                        new ServiceStatus("demo-web", ActiveState.ACTIVE, "running", 0, NOW),
                        new ServiceStatus("racpr-mariadb", ActiveState.INACTIVE, "dead", 0, NOW)),
                List.of(new HealthCheckResult("website", "http://localhost:8088/", 500, 10L, false, "HTTP 500", NOW)),
                List.of(new DiskUsage("/var/lib/racpr-demo", 1000L, 950L)));
        Diagnosis depDiagnosis = engine.diagnose(depDownAndDisk, archGraph, new DiagnosisContext(Map.of("website", 5), 3))
                .orElseThrow();
        assertEquals(FailureClass.DEPENDENCY_DOWN, depDiagnosis.failureClass());
        assertEquals("racpr-mariadb", depDiagnosis.likelyRootCause());

        // 2. Crash beats disk pressure on the crashed service
        TelemetrySnapshot crashAndDisk = new TelemetrySnapshot(
                "vm-1",
                NOW,
                List.of(
                        new ServiceStatus("demo-web", ActiveState.FAILED, "failed", 1, NOW),
                        new ServiceStatus("racpr-mariadb", ActiveState.ACTIVE, "running", 0, NOW)),
                List.of(new HealthCheckResult("website", "http://localhost:8088/", 500, 10L, false, "HTTP 500", NOW)),
                List.of(new DiskUsage("/var/lib/racpr-demo", 1000L, 950L)));
        Diagnosis crashDiagnosis = engine.diagnose(crashAndDisk, archGraph, new DiagnosisContext(Map.of("website", 5), 3))
                .orElseThrow();
        assertEquals(FailureClass.CRASH, crashDiagnosis.failureClass());
        assertEquals("demo-web", crashDiagnosis.likelyRootCause());

        // 3. Disk pressure beats hang and gets HIGH confidence when health target is also unhealthy
        TelemetrySnapshot diskAndHang = new TelemetrySnapshot(
                "vm-1",
                NOW,
                List.of(
                        new ServiceStatus("demo-web", ActiveState.ACTIVE, "running", 0, NOW),
                        new ServiceStatus("racpr-mariadb", ActiveState.ACTIVE, "running", 0, NOW)),
                List.of(new HealthCheckResult("website", "http://localhost:8088/", 500, 10L, false, "HTTP 500", NOW)),
                List.of(new DiskUsage("/var/lib/racpr-demo", 1000L, 950L)));
        Diagnosis diskHigh = engine.diagnose(diskAndHang, archGraph, new DiagnosisContext(Map.of("website", 5), 3))
                .orElseThrow();
        assertEquals(FailureClass.DISK_PRESSURE, diskHigh.failureClass());
        assertEquals("demo-web", diskHigh.likelyRootCause());
        assertEquals(Confidence.HIGH, diskHigh.confidence());

        // 4. Disk pressure alone gets MEDIUM confidence
        TelemetrySnapshot diskOnly = new TelemetrySnapshot(
                "vm-1",
                NOW,
                List.of(
                        new ServiceStatus("demo-web", ActiveState.ACTIVE, "running", 0, NOW),
                        new ServiceStatus("racpr-mariadb", ActiveState.ACTIVE, "running", 0, NOW)),
                List.of(new HealthCheckResult("website", "http://localhost:8088/", 200, 10L, true, null, NOW)),
                List.of(new DiskUsage("/var/lib/racpr-demo", 1000L, 920L)));
        Diagnosis diskMedium = engine.diagnose(diskOnly, archGraph).orElseThrow();
        assertEquals(FailureClass.DISK_PRESSURE, diskMedium.failureClass());
        assertEquals("demo-web", diskMedium.likelyRootCause());
        assertEquals(Confidence.MEDIUM, diskMedium.confidence());
    }

    @Test
    void hangRequiresConsecutiveUnhealthySnapshotsAndResetsOnHealthySnapshot() {
        HealthStreakTracker tracker = new HealthStreakTracker();
        PolicyProperties policy = new PolicyProperties();
        policy.getHang().setConsecutiveSnapshots(3);

        IncidentService incidentService = new IncidentService(
                new InMemoryIncidentStore(50),
                new FailureDetector(),
                engine,
                archGraph,
                Clock.fixed(NOW, ZoneOffset.UTC),
                null,
                null,
                null,
                null,
                null,
                policy,
                null,
                tracker);

        TelemetrySnapshot unhealthy = unhealthyWebSnapshot("vm-hang", NOW);
        TelemetrySnapshot healthy = healthyWebSnapshot("vm-hang", NOW.plusSeconds(5));

        // Snapshots 1 and 2 stay LOW / null / UNKNOWN
        Incident s1 = incidentService.process(unhealthy).orElseThrow();
        assertNull(s1.rootCause());
        assertEquals(Confidence.LOW, s1.confidence());
        assertTrue(s1.events().stream().anyMatch(e ->
                "DIAGNOSIS_RECORDED".equals(e.type()) && e.detail().contains("failureClass=UNKNOWN")));

        Incident s2 = incidentService.process(unhealthyWebSnapshot("vm-hang", NOW.plusSeconds(1))).orElseThrow();
        assertNull(s2.rootCause());
        assertEquals(Confidence.LOW, s2.confidence());
        assertEquals(2, tracker.streak("vm-hang", "website"));

        // Healthy snapshot resets streak
        incidentService.process(healthy);
        assertEquals(0, tracker.streak("vm-hang", "website"));

        // Must accumulate 3 consecutive unhealthy snapshots again before HANG triggers
        incidentService.process(unhealthyWebSnapshot("vm-hang", NOW.plusSeconds(10)));
        incidentService.process(unhealthyWebSnapshot("vm-hang", NOW.plusSeconds(11)));
        assertEquals(2, tracker.streak("vm-hang", "website"));

        Incident s3 = incidentService.process(unhealthyWebSnapshot("vm-hang", NOW.plusSeconds(12))).orElseThrow();
        assertEquals(3, tracker.streak("vm-hang", "website"));
        assertEquals("demo-web", s3.rootCause());
        assertEquals(Confidence.MEDIUM, s3.confidence());
        assertTrue(s3.events().stream().anyMatch(e ->
                "DIAGNOSIS_RECORDED".equals(e.type()) && e.detail().contains("failureClass=HANG")));
    }

    @Test
    void generatesCandidatesPerFailureClassRespectingDiskProfileAndNeverRestartingForDisk() {
        TelemetrySnapshot base = unhealthyWebSnapshot("vm-1", NOW);

        // CRASH
        Diagnosis crash = new Diagnosis("demo-web", Confidence.HIGH, List.of(), List.of(), "crash", FailureClass.CRASH);
        TelemetrySnapshot crashedSnap = new TelemetrySnapshot(
                "vm-1",
                NOW,
                List.of(
                        new ServiceStatus("demo-web", ActiveState.FAILED, "failed", 1, NOW),
                        new ServiceStatus("racpr-mariadb", ActiveState.ACTIVE, "running", 0, NOW)),
                List.of());
        List<ActionCandidate> crashCandidates = candidateGenerator.generate(
                crash, new IncidentContext(null, crashedSnap, crash, archGraph));
        assertEquals(1, crashCandidates.size());
        assertEquals(ActionType.START_SERVICE, crashCandidates.getFirst().type());

        // DEPENDENCY_DOWN
        TelemetrySnapshot depSnap = new TelemetrySnapshot(
                "vm-1",
                NOW,
                List.of(
                        new ServiceStatus("demo-web", ActiveState.ACTIVE, "running", 0, NOW),
                        new ServiceStatus("racpr-mariadb", ActiveState.INACTIVE, "dead", 0, NOW)),
                List.of(new HealthCheckResult("website", "http://localhost:8088/", 500, 10L, false, "HTTP 500", NOW)));
        Diagnosis dep = engine.diagnose(depSnap, archGraph).orElseThrow();
        List<ActionCandidate> depCandidates = candidateGenerator.generate(
                dep, new IncidentContext(null, depSnap, dep, archGraph));
        assertTrue(depCandidates.stream().anyMatch(c ->
                c.type() == ActionType.START_SERVICE && "racpr-mariadb".equals(c.targetService())));
        assertTrue(depCandidates.stream().anyMatch(c ->
                c.type() == ActionType.RESTART_SERVICE && "demo-web".equals(c.targetService())));

        // HANG -> only RESTART_SERVICE
        Diagnosis hang = new Diagnosis("demo-web", Confidence.MEDIUM, List.of(), List.of(), "hung", FailureClass.HANG);
        List<ActionCandidate> hangCandidates = candidateGenerator.generate(
                hang, new IncidentContext(null, base, hang, archGraph));
        assertEquals(1, hangCandidates.size());
        assertEquals(ActionType.RESTART_SERVICE, hangCandidates.getFirst().type());
        assertEquals("demo-web", hangCandidates.getFirst().targetService());

        // DISK_PRESSURE -> only CLEAN_PATH, never RESTART_SERVICE
        Diagnosis disk = new Diagnosis(
                "demo-web", Confidence.HIGH, List.of(), List.of(), "disk full", FailureClass.DISK_PRESSURE);
        List<ActionCandidate> diskCandidates = candidateGenerator.generate(
                disk, new IncidentContext(null, base, disk, archGraph));
        assertEquals(1, diskCandidates.size());
        assertEquals(ActionType.CLEAN_PATH, diskCandidates.getFirst().type());
        assertFalse(diskCandidates.stream().anyMatch(c -> c.type() == ActionType.RESTART_SERVICE));

        // DISK_PRESSURE when profile disallows CLEAN_PATH -> empty
        DependencyGraph disallowedGraph = new DependencyConfigLoader().load("""
                services:
                  demo-web:
                    allowedActions: [START_SERVICE, RESTART_SERVICE]
                    diskMount: /var/lib/racpr-demo
                    diskThresholdPercent: 90
                """);
        assertTrue(candidateGenerator.generate(
                disk, new IncidentContext(null, base, disk, disallowedGraph)).isEmpty());

        // UNKNOWN with null root cause -> empty
        Diagnosis unknownNull = new Diagnosis(null, Confidence.LOW, List.of(), List.of(), "observing", FailureClass.UNKNOWN);
        assertTrue(candidateGenerator.generate(
                unknownNull, new IncidentContext(null, base, unknownNull, archGraph)).isEmpty());
    }

    private static TelemetrySnapshot unhealthyWebSnapshot(String hostId, Instant at) {
        return new TelemetrySnapshot(
                hostId,
                at,
                List.of(
                        new ServiceStatus("demo-web", ActiveState.ACTIVE, "running", 0, at),
                        new ServiceStatus("racpr-mariadb", ActiveState.ACTIVE, "running", 0, at)),
                List.of(new HealthCheckResult("website", "http://localhost:8088/", 500, 20L, false, "HTTP 500", at)));
    }

    private static TelemetrySnapshot healthyWebSnapshot(String hostId, Instant at) {
        return new TelemetrySnapshot(
                hostId,
                at,
                List.of(
                        new ServiceStatus("demo-web", ActiveState.ACTIVE, "running", 0, at),
                        new ServiceStatus("racpr-mariadb", ActiveState.ACTIVE, "running", 0, at)),
                List.of(new HealthCheckResult("website", "http://localhost:8088/", 200, 10L, true, null, at)));
    }
}
