package com.racpr.controller.incident;

import com.racpr.common.model.ActiveState;
import com.racpr.common.model.HealthCheckResult;
import com.racpr.common.model.ServiceStatus;
import com.racpr.common.model.TelemetrySnapshot;
import com.racpr.controller.dependency.DependencyConfigLoader;
import com.racpr.controller.dependency.DependencyGraph;
import com.racpr.controller.detection.FailureDetector;
import com.racpr.controller.diagnosis.Confidence;
import com.racpr.controller.diagnosis.DiagnosisEngine;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IncidentServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-07T01:00:00Z");

    private final DependencyGraph graph = new DependencyConfigLoader().loadFromClasspath("dependencies.yml");
    private final IncidentStore store = new InMemoryIncidentStore(10);
    private final IncidentService service = new IncidentService(
            store,
            new FailureDetector(),
            new DiagnosisEngine(),
            graph,
            Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    void opensDiagnosedIncidentOnPhase1Snapshot() {
        Optional<Incident> result = service.process(phase1Snapshot("vm-1"));

        Incident incident = result.orElseThrow();
        assertEquals("vm-1", incident.hostId());
        assertEquals(IncidentStatus.DIAGNOSED, incident.status());
        assertEquals("mysql", incident.rootCause());
        assertEquals(Confidence.HIGH, incident.confidence());
        assertEquals(NOW, incident.openedAt());
        assertNull(incident.closedAt());
        assertTrue(incident.events().stream().anyMatch(e -> "INCIDENT_OPENED".equals(e.type())));
        assertTrue(incident.events().stream().anyMatch(e -> "DIAGNOSIS_RECORDED".equals(e.type())));
        assertTrue(incident.events().stream().anyMatch(e -> "EVIDENCE".equals(e.type())));
    }

    @Test
    void updatesExistingOpenIncidentWithoutDuplicatesOnRepeatedSnapshots() {
        Incident first = service.process(phase1Snapshot("vm-1")).orElseThrow();
        Incident second = service.process(phase1Snapshot("vm-1")).orElseThrow();

        assertEquals(first.id(), second.id());
        assertEquals(1, service.listIncidents().size());
        assertTrue(second.events().size() > first.events().size());
    }

    @Test
    void healthySnapshotOpensNothing() {
        Optional<Incident> result = service.process(healthySnapshot("vm-1"));

        assertTrue(result.isEmpty());
        assertTrue(service.listIncidents().isEmpty());
    }

    @Test
    void symptomsClearedRecordsEventWithoutResolvingIncident() {
        Incident opened = service.process(phase1Snapshot("vm-1")).orElseThrow();

        Incident afterClear = service.process(healthySnapshot("vm-1")).orElseThrow();

        assertEquals(opened.id(), afterClear.id());
        assertEquals(IncidentStatus.DIAGNOSED, afterClear.status());
        assertNull(afterClear.closedAt());
        assertTrue(afterClear.events().stream().anyMatch(e -> "SYMPTOMS_CLEARED".equals(e.type())));
    }

    private static TelemetrySnapshot phase1Snapshot(String hostId) {
        return new TelemetrySnapshot(
                hostId,
                NOW,
                List.of(
                        new ServiceStatus("apache2", ActiveState.ACTIVE, "running", 0, NOW),
                        new ServiceStatus("mysql", ActiveState.INACTIVE, "dead", 0, NOW)),
                List.of(new HealthCheckResult(
                        "website", "http://localhost/health", 500, 30L, false, "HTTP 500", NOW)));
    }

    private static TelemetrySnapshot healthySnapshot(String hostId) {
        return new TelemetrySnapshot(
                hostId,
                NOW,
                List.of(
                        new ServiceStatus("apache2", ActiveState.ACTIVE, "running", 0, NOW),
                        new ServiceStatus("mysql", ActiveState.ACTIVE, "running", 0, NOW)),
                List.of(new HealthCheckResult(
                        "website", "http://localhost/health", 200, 10L, true, null, NOW)));
    }
}
