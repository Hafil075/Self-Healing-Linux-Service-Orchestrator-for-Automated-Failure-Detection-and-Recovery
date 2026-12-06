package com.racpr.controller.diagnosis;

import com.racpr.common.model.ActiveState;
import com.racpr.common.model.HealthCheckResult;
import com.racpr.common.model.ServiceStatus;
import com.racpr.common.model.TelemetrySnapshot;
import com.racpr.controller.dependency.DependencyConfigLoader;
import com.racpr.controller.dependency.DependencyGraph;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DiagnosisEngineTest {

    private static final Instant NOW = Instant.parse("2026-12-06T23:55:00Z");

    private final DependencyConfigLoader loader = new DependencyConfigLoader();
    private final DependencyGraph defaultGraph = loader.loadFromClasspath("dependencies.yml");
    private final DiagnosisEngine engine = new DiagnosisEngine();

    @Test
    void phase1ScenarioDiagnosesMysqlWithHighConfidenceAndBothObservations() {
        TelemetrySnapshot snapshot = new TelemetrySnapshot(
                "vm-1",
                NOW,
                List.of(
                        new ServiceStatus("apache2", ActiveState.ACTIVE, "running", 0, NOW),
                        new ServiceStatus("mysql", ActiveState.INACTIVE, "dead", 0, NOW)),
                List.of(new HealthCheckResult(
                        "website", "http://localhost/health", 500, 42L, false, "HTTP 500", NOW)));

        Diagnosis diagnosis = engine.diagnose(snapshot, defaultGraph).orElseThrow();

        assertEquals("mysql", diagnosis.likelyRootCause());
        assertEquals(Confidence.HIGH, diagnosis.confidence());
        assertEquals(2, diagnosis.symptoms().size());

        String allEvidence = diagnosis.evidence().stream()
                .map(EvidenceItem::description)
                .reduce("", (a, b) -> a + " | " + b);
        assertTrue(allEvidence.contains("website"), allEvidence);
        assertTrue(allEvidence.contains("500"), allEvidence);
        assertTrue(allEvidence.contains("apache2"), allEvidence);
        assertTrue(allEvidence.contains("mysql"), allEvidence);
        assertTrue(allEvidence.contains("INACTIVE"), allEvidence);

        assertLikelyLanguageWithoutCertainty(diagnosis.explanation());
    }

    @Test
    void transitiveChainDiagnosesLowestFailingServiceC() {
        DependencyGraph chainGraph = loader.load("""
                services:
                  a:
                    dependsOn: [b]
                    healthTarget: site
                    importance: high
                  b:
                    dependsOn: [c]
                    importance: high
                  c:
                    dependsOn: []
                    importance: critical
                healthTargets:
                  site:
                    url: http://localhost/site
                    timeoutMs: 2000
                """);

        TelemetrySnapshot snapshot = new TelemetrySnapshot(
                "vm-1",
                NOW,
                List.of(
                        new ServiceStatus("a", ActiveState.ACTIVE, "running", 0, NOW),
                        new ServiceStatus("b", ActiveState.ACTIVE, "running", 0, NOW),
                        new ServiceStatus("c", ActiveState.INACTIVE, "dead", 0, NOW)),
                List.of(new HealthCheckResult(
                        "site", "http://localhost/site", 503, 18L, false, "HTTP 503", NOW)));

        Diagnosis diagnosis = engine.diagnose(snapshot, chainGraph).orElseThrow();

        assertEquals("c", diagnosis.likelyRootCause());
        assertEquals(Confidence.HIGH, diagnosis.confidence());
        assertLikelyLanguageWithoutCertainty(diagnosis.explanation());
    }

    @Test
    void twoFailingUpstreamsSelectsDeepestFailingService() {
        DependencyGraph chainGraph = loader.load("""
                services:
                  a:
                    dependsOn: [b]
                    healthTarget: site
                    importance: high
                  b:
                    dependsOn: [c]
                    importance: high
                  c:
                    dependsOn: []
                    importance: medium
                """);

        TelemetrySnapshot snapshot = new TelemetrySnapshot(
                "vm-1",
                NOW,
                List.of(
                        new ServiceStatus("a", ActiveState.ACTIVE, "running", 0, NOW),
                        new ServiceStatus("b", ActiveState.FAILED, "failed", 1, NOW),
                        new ServiceStatus("c", ActiveState.INACTIVE, "dead", 0, NOW)),
                List.of(new HealthCheckResult(
                        "site", "http://localhost/site", 502, 20L, false, "Bad Gateway", NOW)));

        Diagnosis diagnosis = engine.diagnose(snapshot, chainGraph).orElseThrow();

        assertEquals("c", diagnosis.likelyRootCause());
        assertEquals(Confidence.HIGH, diagnosis.confidence());
        assertLikelyLanguageWithoutCertainty(diagnosis.explanation());
    }

    @Test
    void serviceItselfFailedWithHealthyUpstreamDiagnosesServiceWithHighConfidence() {
        TelemetrySnapshot snapshot = new TelemetrySnapshot(
                "vm-1",
                NOW,
                List.of(
                        new ServiceStatus("apache2", ActiveState.FAILED, "failed", 3, NOW),
                        new ServiceStatus("mysql", ActiveState.ACTIVE, "running", 0, NOW)),
                List.of(new HealthCheckResult(
                        "website", "http://localhost/health", null, 2000L, false, "Connection refused", NOW)));

        Diagnosis diagnosis = engine.diagnose(snapshot, defaultGraph).orElseThrow();

        assertEquals("apache2", diagnosis.likelyRootCause());
        assertEquals(Confidence.HIGH, diagnosis.confidence());
        assertLikelyLanguageWithoutCertainty(diagnosis.explanation());
    }

    @Test
    void unhealthyEndpointWithAllServicesActiveDiagnosesLowConfidenceAppFault() {
        TelemetrySnapshot snapshot = new TelemetrySnapshot(
                "vm-1",
                NOW,
                List.of(
                        new ServiceStatus("apache2", ActiveState.ACTIVE, "running", 0, NOW),
                        new ServiceStatus("mysql", ActiveState.ACTIVE, "running", 0, NOW)),
                List.of(new HealthCheckResult(
                        "website", "http://localhost/health", 500, 15L, false, "NullPointerException", NOW)));

        Diagnosis diagnosis = engine.diagnose(snapshot, defaultGraph).orElseThrow();

        assertNull(diagnosis.likelyRootCause());
        assertEquals(Confidence.LOW, diagnosis.confidence());
        assertTrue(diagnosis.evidence().stream()
                .anyMatch(e -> e.description().toLowerCase(Locale.ROOT).contains("application-level fault")));
        assertLikelyLanguageWithoutCertainty(diagnosis.explanation());
    }

    @Test
    void missingDependencyFromSnapshotReducesConfidenceWithExplanation() {
        // Case 1: website unhealthy, apache2 ACTIVE, mysql omitted from snapshot
        TelemetrySnapshot missingMysqlWithUnhealthySite = new TelemetrySnapshot(
                "vm-1",
                NOW,
                List.of(new ServiceStatus("apache2", ActiveState.ACTIVE, "running", 0, NOW)),
                List.of(new HealthCheckResult(
                        "website", "http://localhost/health", 500, 25L, false, "HTTP 500", NOW)));

        Diagnosis diag1 = engine.diagnose(missingMysqlWithUnhealthySite, defaultGraph).orElseThrow();
        assertNull(diag1.likelyRootCause());
        assertEquals(Confidence.MEDIUM, diag1.confidence());
        assertTrue(diag1.evidence().stream()
                .anyMatch(e -> e.description().contains("mysql")
                        && e.description().toLowerCase(Locale.ROOT).contains("missing")));
        assertLikelyLanguageWithoutCertainty(diag1.explanation());

        // Case 2: apache2 FAILED while mysql is missing from snapshot
        TelemetrySnapshot missingMysqlWithFailedApache = new TelemetrySnapshot(
                "vm-1",
                NOW,
                List.of(new ServiceStatus("apache2", ActiveState.FAILED, "failed", 1, NOW)),
                List.of());

        Diagnosis diag2 = engine.diagnose(missingMysqlWithFailedApache, defaultGraph).orElseThrow();
        assertNull(diag2.likelyRootCause());
        assertEquals(Confidence.MEDIUM, diag2.confidence());
        assertTrue(diag2.evidence().stream()
                .anyMatch(e -> e.description().contains("mysql")
                        && e.description().toLowerCase(Locale.ROOT).contains("unknown")));
        assertLikelyLanguageWithoutCertainty(diag2.explanation());
    }

    @Test
    void healthySystemReturnsEmptyDiagnosis() {
        TelemetrySnapshot snapshot = new TelemetrySnapshot(
                "vm-1",
                NOW,
                List.of(
                        new ServiceStatus("apache2", ActiveState.ACTIVE, "running", 0, NOW),
                        new ServiceStatus("mysql", ActiveState.ACTIVE, "running", 0, NOW)),
                List.of(new HealthCheckResult(
                        "website", "http://localhost/health", 200, 10L, true, null, NOW)));

        Optional<Diagnosis> diagnosis = engine.diagnose(snapshot, defaultGraph);
        assertTrue(diagnosis.isEmpty());
    }

    @Test
    void unknownServiceInSnapshotIsIgnoredAndProducesEmptyDiagnosisWhenKnownServicesHealthy() {
        TelemetrySnapshot snapshot = new TelemetrySnapshot(
                "vm-1",
                NOW,
                List.of(
                        new ServiceStatus("apache2", ActiveState.ACTIVE, "running", 0, NOW),
                        new ServiceStatus("mysql", ActiveState.ACTIVE, "running", 0, NOW),
                        new ServiceStatus("memcached", ActiveState.FAILED, "failed", 9, NOW)),
                List.of(new HealthCheckResult(
                        "website", "http://localhost/health", 200, 10L, true, null, NOW)));

        Optional<Diagnosis> diagnosis = engine.diagnose(snapshot, defaultGraph);
        assertTrue(diagnosis.isEmpty());
    }

    private static void assertLikelyLanguageWithoutCertainty(String explanation) {
        String lower = explanation.toLowerCase(Locale.ROOT);
        assertTrue(lower.contains("likely"), "Explanation must say 'likely': " + explanation);
        assertFalse(lower.contains("caused by"), "Explanation must not claim causation: " + explanation);
        assertFalse(lower.contains("proves"), "Explanation must not claim proof: " + explanation);
        assertFalse(lower.contains("proven"), "Explanation must not claim proof: " + explanation);
        assertFalse(lower.contains("definitely"), "Explanation must not claim certainty: " + explanation);
        assertFalse(lower.contains("certainly"), "Explanation must not claim certainty: " + explanation);
    }
}
