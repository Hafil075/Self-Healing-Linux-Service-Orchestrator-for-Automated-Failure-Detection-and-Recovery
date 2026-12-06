package com.racpr.controller.detection;

import com.racpr.common.model.ActiveState;
import com.racpr.common.model.HealthCheckResult;
import com.racpr.common.model.ServiceStatus;
import com.racpr.common.model.TelemetrySnapshot;
import com.racpr.controller.dependency.DependencyConfigLoader;
import com.racpr.controller.dependency.DependencyGraph;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FailureDetectorTest {

    private static final Instant NOW = Instant.parse("2026-12-06T23:50:00Z");

    private final DependencyGraph defaultGraph =
            new DependencyConfigLoader().loadFromClasspath("dependencies.yml");
    private final FailureDetector detector = new FailureDetector(defaultGraph);

    @Test
    void detectsHealthySystemAsNoSymptoms() {
        TelemetrySnapshot snapshot = new TelemetrySnapshot(
                "vm-1",
                NOW,
                List.of(
                        new ServiceStatus("apache2", ActiveState.ACTIVE, "running", 0, NOW),
                        new ServiceStatus("mysql", ActiveState.ACTIVE, "running", 0, NOW)),
                List.of(new HealthCheckResult(
                        "website", "http://localhost/health", 200, 11L, true, null, NOW)));

        List<Symptom> symptoms = detector.detect(snapshot);
        assertTrue(symptoms.isEmpty());
    }

    @Test
    void detectsUnhealthyHealthCheckAndInactiveServiceMappedThroughGraph() {
        TelemetrySnapshot snapshot = new TelemetrySnapshot(
                "vm-1",
                NOW,
                List.of(
                        new ServiceStatus("apache2", ActiveState.ACTIVE, "running", 0, NOW),
                        new ServiceStatus("mysql", ActiveState.INACTIVE, "dead", 0, NOW)),
                List.of(new HealthCheckResult(
                        "website", "http://localhost/health", 500, 35L, false, "HTTP 500", NOW)));

        List<Symptom> symptoms = detector.detect(snapshot);

        assertEquals(2, symptoms.size());
        assertTrue(symptoms.stream().anyMatch(s ->
                s.type() == SymptomType.HEALTH_CHECK_UNHEALTHY
                        && "apache2".equals(s.serviceName())
                        && "website".equals(s.healthTarget())));
        assertTrue(symptoms.stream().anyMatch(s ->
                s.type() == SymptomType.SERVICE_INACTIVE
                        && "mysql".equals(s.serviceName())));
    }

    @Test
    void ignoresUnknownServicesWithoutError() {
        TelemetrySnapshot snapshot = new TelemetrySnapshot(
                "vm-1",
                NOW,
                List.of(
                        new ServiceStatus("apache2", ActiveState.ACTIVE, "running", 0, NOW),
                        new ServiceStatus("mysql", ActiveState.ACTIVE, "running", 0, NOW),
                        new ServiceStatus("redis", ActiveState.FAILED, "failed", 4, NOW)),
                List.of(new HealthCheckResult(
                        "website", "http://localhost/health", 200, 9L, true, null, NOW)));

        List<Symptom> symptoms = detector.detect(snapshot);
        assertTrue(symptoms.isEmpty());
    }

    @Test
    void detectsRestartCountIncreaseForKnownServicesOnly() {
        TelemetrySnapshot previous = new TelemetrySnapshot(
                "vm-1",
                NOW.minusSeconds(10),
                List.of(
                        new ServiceStatus("apache2", ActiveState.ACTIVE, "running", 1, NOW.minusSeconds(10)),
                        new ServiceStatus("mysql", ActiveState.ACTIVE, "running", 0, NOW.minusSeconds(10)),
                        new ServiceStatus("redis", ActiveState.ACTIVE, "running", 0, NOW.minusSeconds(10))),
                List.of(new HealthCheckResult(
                        "website", "http://localhost/health", 200, 8L, true, null, NOW.minusSeconds(10))));

        TelemetrySnapshot current = new TelemetrySnapshot(
                "vm-1",
                NOW,
                List.of(
                        new ServiceStatus("apache2", ActiveState.ACTIVE, "running", 1, NOW),
                        new ServiceStatus("mysql", ActiveState.ACTIVE, "running", 2, NOW),
                        new ServiceStatus("redis", ActiveState.ACTIVE, "running", 5, NOW)),
                List.of(new HealthCheckResult(
                        "website", "http://localhost/health", 200, 8L, true, null, NOW)));

        List<Symptom> symptoms = detector.detect(current, previous);

        assertEquals(1, symptoms.size());
        Symptom restartSymptom = symptoms.getFirst();
        assertEquals(SymptomType.RESTART_COUNT_INCREASED, restartSymptom.type());
        assertEquals("mysql", restartSymptom.serviceName());
        assertTrue(restartSymptom.detail().contains("0"));
        assertTrue(restartSymptom.detail().contains("2"));
    }

    @Test
    void doesNotEmitRestartSymptomWhenCountUnchangedOrDecreased() {
        TelemetrySnapshot previous = new TelemetrySnapshot(
                "vm-1",
                NOW.minusSeconds(10),
                List.of(new ServiceStatus("mysql", ActiveState.ACTIVE, "running", 3, NOW.minusSeconds(10))),
                List.of());

        TelemetrySnapshot current = new TelemetrySnapshot(
                "vm-1",
                NOW,
                List.of(new ServiceStatus("mysql", ActiveState.ACTIVE, "running", 0, NOW)),
                List.of());

        assertTrue(detector.detect(current, previous).isEmpty());
    }
}
