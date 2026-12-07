package com.racpr.controller.verification;

import com.racpr.common.model.ActionCommand;
import com.racpr.common.model.ActionResult;
import com.racpr.common.model.ActionType;
import com.racpr.common.model.ActiveState;
import com.racpr.common.model.HealthCheckResult;
import com.racpr.common.model.ServiceStatus;
import com.racpr.common.model.TelemetrySnapshot;
import com.racpr.controller.config.PolicyProperties;
import com.racpr.controller.dependency.DependencyConfigLoader;
import com.racpr.controller.dependency.DependencyGraph;
import com.racpr.controller.detection.FailureDetector;
import com.racpr.controller.diagnosis.DiagnosisEngine;
import com.racpr.controller.incident.InMemoryIncidentStore;
import com.racpr.controller.incident.Incident;
import com.racpr.controller.incident.IncidentService;
import com.racpr.controller.incident.IncidentStatus;
import com.racpr.controller.policy.ActionHistory;
import com.racpr.controller.policy.ImpactGate;
import com.racpr.controller.policy.PermissionGate;
import com.racpr.controller.policy.PolicyGuard;
import com.racpr.controller.policy.PreconditionGate;
import com.racpr.controller.policy.RateLimitGate;
import com.racpr.controller.policy.ReversibilityGate;
import com.racpr.controller.policy.WhitelistGate;
import com.racpr.controller.recovery.InMemoryActionQueue;
import com.racpr.controller.recovery.QueuedAction;
import com.racpr.controller.risk.ActionCandidateGenerator;
import com.racpr.controller.risk.RiskEvaluator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VerificationAndEscalationLifecycleTest {

    private static final Instant T0 = Instant.parse("2026-12-07T08:00:00Z");

    private DependencyGraph graph;
    private PolicyProperties policy;
    private Clock fixedClock;
    private InMemoryIncidentStore incidentStore;
    private InMemoryActionQueue actionQueue;
    private ActionHistory actionHistory;
    private VerificationManager verificationManager;
    private IncidentService incidentService;

    @BeforeEach
    void setUp() {
        graph = new DependencyConfigLoader().loadFromClasspath("dependencies.yml");
        fixedClock = Clock.fixed(T0, ZoneOffset.UTC);

        policy = new PolicyProperties();
        policy.getWhitelist().setServices(List.of("apache2", "mysql"));
        policy.getWhitelist().setActions(List.of(ActionType.START_SERVICE, ActionType.RESTART_SERVICE));
        policy.setAutoApprove(List.of(ActionType.START_SERVICE));
        policy.validate();

        incidentStore = new InMemoryIncidentStore(100);
        actionQueue = new InMemoryActionQueue(100, fixedClock);
        actionHistory = new ActionHistory();
        verificationManager = new VerificationManager(policy, fixedClock);

        PolicyGuard policyGuard = new PolicyGuard(List.of(
                new WhitelistGate(policy),
                new PermissionGate(policy),
                new PreconditionGate(),
                new ReversibilityGate(policy),
                new ImpactGate(policy),
                new RateLimitGate(policy, actionHistory, fixedClock)));

        incidentService = new IncidentService(
                incidentStore,
                new FailureDetector(),
                new DiagnosisEngine(),
                graph,
                fixedClock,
                new ActionCandidateGenerator(),
                policyGuard,
                new RiskEvaluator(policy),
                actionQueue,
                actionHistory,
                policy,
                verificationManager);
    }

    @Test
    void successPathResolvesIncidentAfterSustainedVerificationWindowWithoutRestartingApache() {
        Incident opened = incidentService.process(phase1Down("vm-1", T0)).orElseThrow();
        assertEquals(IncidentStatus.ACTION_APPROVED, opened.status());
        assertEquals("mysql", opened.rootCause());

        List<ActionCommand> pending = actionQueue.dispatchPendingForHost("vm-1");
        assertEquals(1, pending.size());
        ActionCommand command = pending.getFirst();
        assertEquals(ActionType.START_SERVICE, command.type());
        assertEquals("mysql", command.targetService());

        ActionResult successResult = new ActionResult(
                command.actionId(), true, "mysql started", 180L, T0.plusSeconds(2));
        QueuedAction completed = actionQueue.recordResult(successResult).orElseThrow();
        Incident verifying = incidentService.recordActionResult(completed).orElseThrow();
        assertEquals(IncidentStatus.VERIFYING, verifying.status());
        assertTrue(verifying.events().stream().anyMatch(e ->
                "ACTION_RESULT".equals(e.type())
                        && e.detail().contains("success=true")
                        && e.detail().contains("durationMs=180")));
        assertTrue(verifying.events().stream().anyMatch(e -> "ACTION_EXECUTED".equals(e.type())));

        // First healthy snapshot starts the 30s observation window.
        Incident firstHealthy = incidentService.process(healthy("vm-1", T0.plusSeconds(5))).orElseThrow();
        assertEquals(IncidentStatus.VERIFYING, firstHealthy.status());
        assertNull(firstHealthy.closedAt());

        // Still inside the 30s window at +20s -> remains VERIFYING.
        Incident midWindow = incidentService.process(healthy("vm-1", T0.plusSeconds(20))).orElseThrow();
        assertEquals(IncidentStatus.VERIFYING, midWindow.status());
        assertNull(midWindow.closedAt());

        // Sustained 30s from +5s reached at +35s -> RESOLVED with VERIFICATION_PASSED.
        Incident resolved = incidentService.process(healthy("vm-1", T0.plusSeconds(35))).orElseThrow();
        assertEquals(IncidentStatus.RESOLVED, resolved.status());
        assertNotNull(resolved.closedAt());
        assertFalse(resolved.isOpen());
        assertTrue(resolved.events().stream().anyMatch(e -> "VERIFICATION_PASSED".equals(e.type())));

        // Exactly one action ever queued: START_SERVICE(mysql), never RESTART_SERVICE(apache2).
        assertEquals(1, actionQueue.findAll().size());
        assertTrue(actionQueue.findAll().stream().noneMatch(q ->
                q.command().type() == ActionType.RESTART_SERVICE && "apache2".equals(q.command().targetService())));
    }

    @Test
    void stuckPathTimesOutToEscalatedWithSingleActionAndNoAutomaticRollback() {
        incidentService.process(phase1Down("vm-1", T0));
        ActionCommand cmd = actionQueue.dispatchPendingForHost("vm-1").getFirst();

        // Dry-run style ActionResult: reports success=true, but mysql remains INACTIVE.
        ActionResult dryRunSuccess = new ActionResult(
                cmd.actionId(), true, "dry-run: would start mysql", 5L, T0.plusSeconds(1));
        QueuedAction completed = actionQueue.recordResult(dryRunSuccess).orElseThrow();
        incidentService.recordActionResult(completed);

        Incident stillDown = incidentService.process(phase1Down("vm-1", T0.plusSeconds(30))).orElseThrow();
        assertEquals(IncidentStatus.VERIFYING, stillDown.status());

        // After 60s timeout since ActionResult (+1s + 60s = +61s) -> VERIFICATION_FAILED + ESCALATED.
        Incident timedOut = incidentService.process(phase1Down("vm-1", T0.plusSeconds(61))).orElseThrow();
        assertEquals(IncidentStatus.ESCALATED, timedOut.status());
        assertNull(timedOut.closedAt());
        assertTrue(timedOut.isOpen());
        assertTrue(timedOut.events().stream().anyMatch(e -> "VERIFICATION_FAILED".equals(e.type())));
        assertTrue(timedOut.events().stream().anyMatch(e ->
                "ROLLBACK_SKIPPED".equals(e.type())
                        && e.detail().contains("reversible=true")
                        && e.detail().toLowerCase().contains("no automatic rollback")));

        assertEquals(1, actionQueue.findAll().size());
    }

    @Test
    void twentyRepeatedDownSnapshotsProduceOneIncidentOneActionAndNoRepeatedGateSpam() {
        Incident first = incidentService.process(phase1Down("vm-1", T0)).orElseThrow();
        long initialGateEvents = first.events().stream().filter(e -> "GATE_EVALUATED".equals(e.type())).count();
        long initialCandidateEvents = first.events().stream().filter(e -> "CANDIDATES_GENERATED".equals(e.type())).count();

        for (int i = 1; i <= 20; i++) {
            incidentService.process(phase1Down("vm-1", T0.plusSeconds(i * 5L)));
        }

        assertEquals(1, incidentStore.findAll().size());
        assertEquals(1, actionQueue.findAll().size());

        Incident latest = incidentStore.findById(first.id()).orElseThrow();
        long gateEventsAfter = latest.events().stream().filter(e -> "GATE_EVALUATED".equals(e.type())).count();
        long candidateEventsAfter = latest.events().stream().filter(e -> "CANDIDATES_GENERATED".equals(e.type())).count();
        long observedEvents = latest.events().stream().filter(e -> "SNAPSHOT_OBSERVED".equals(e.type())).count();

        assertEquals(initialGateEvents, gateEventsAfter);
        assertEquals(initialCandidateEvents, candidateEventsAfter);
        assertEquals(20, observedEvents);
    }

    @Test
    void failingSnapshotInsideVerificationWindowResetsObservationWindow() {
        incidentService.process(phase1Down("vm-1", T0));
        ActionCommand cmd = actionQueue.dispatchPendingForHost("vm-1").getFirst();
        QueuedAction completed = actionQueue.recordResult(
                new ActionResult(cmd.actionId(), true, "started", 50L, T0.plusSeconds(1))).orElseThrow();
        incidentService.recordActionResult(completed);

        // Healthy at +5s -> window starts at +5s.
        incidentService.process(healthy("vm-1", T0.plusSeconds(5)));

        // Unhealthy website at +20s -> resets window!
        Incident reset = incidentService.process(new TelemetrySnapshot(
                "vm-1",
                T0.plusSeconds(20),
                List.of(
                        new ServiceStatus("apache2", ActiveState.ACTIVE, "running", 0, T0.plusSeconds(20)),
                        new ServiceStatus("mysql", ActiveState.ACTIVE, "running", 0, T0.plusSeconds(20))),
                List.of(new HealthCheckResult(
                        "website", "http://localhost/health", 500, 12L, false, "HTTP 500", T0.plusSeconds(20)))))
                .orElseThrow();
        assertEquals(IncidentStatus.VERIFYING, reset.status());

        // Healthy at +25s -> new window starts at +25s.
        incidentService.process(healthy("vm-1", T0.plusSeconds(25)));

        // At +40s: 35s since +5s, but only 15s since +25s -> must NOT resolve yet!
        Incident notYet = incidentService.process(healthy("vm-1", T0.plusSeconds(40))).orElseThrow();
        assertEquals(IncidentStatus.VERIFYING, notYet.status());
        assertNull(notYet.closedAt());

        // At +55s: 30s continuously healthy since +25s -> RESOLVED!
        Incident resolved = incidentService.process(healthy("vm-1", T0.plusSeconds(55))).orElseThrow();
        assertEquals(IncidentStatus.RESOLVED, resolved.status());
        assertNotNull(resolved.closedAt());
    }

    @Test
    void failedActionResultEscalatesIncidentWithRecordedFailure() {
        incidentService.process(phase1Down("vm-1", T0));
        ActionCommand cmd = actionQueue.dispatchPendingForHost("vm-1").getFirst();

        ActionResult failedResult = new ActionResult(
                cmd.actionId(), false, "systemd failed to start mysql", 320L, T0.plusSeconds(3));
        QueuedAction completed = actionQueue.recordResult(failedResult).orElseThrow();
        Incident escalated = incidentService.recordActionResult(completed).orElseThrow();

        assertEquals(IncidentStatus.ESCALATED, escalated.status());
        assertNull(escalated.closedAt());
        assertTrue(escalated.isOpen());
        assertTrue(escalated.events().stream().anyMatch(e ->
                "ACTION_RESULT".equals(e.type())
                        && e.detail().contains("success=false")
                        && e.detail().contains("durationMs=320")
                        && e.detail().contains("systemd failed to start mysql")));
        assertTrue(escalated.events().stream().anyMatch(e -> "ACTION_FAILED".equals(e.type())));
        assertEquals(1, actionQueue.findAll().size());
    }

    @Test
    void escalatedIncidentStaysOpenWithoutDuplicatesAndClosesAfterClearSnapshots() {
        incidentService.process(phase1Down("vm-1", T0));
        ActionCommand cmd = actionQueue.dispatchPendingForHost("vm-1").getFirst();
        QueuedAction completed = actionQueue.recordResult(
                new ActionResult(cmd.actionId(), false, "start failed", 100L, T0.plusSeconds(1))).orElseThrow();
        Incident escalated = incidentService.recordActionResult(completed).orElseThrow();
        assertEquals(IncidentStatus.ESCALATED, escalated.status());
        assertTrue(escalated.isOpen());

        // Repeated snapshots with the same root cause keep the same open incident and skip Policy Guard.
        long gateCountBefore = escalated.events().stream().filter(e -> "GATE_EVALUATED".equals(e.type())).count();
        Incident repeated = incidentService.process(phase1Down("vm-1", T0.plusSeconds(10))).orElseThrow();
        assertEquals(escalated.id(), repeated.id());
        assertEquals(IncidentStatus.ESCALATED, repeated.status());
        assertNull(repeated.closedAt());
        assertEquals(1, incidentStore.findAll().size());
        assertEquals(gateCountBefore,
                repeated.events().stream().filter(e -> "GATE_EVALUATED".equals(e.type())).count());

        // 2 healthy snapshots -> still open (clearSnapshots=3), then 1 down snapshot resets counter.
        incidentService.process(healthy("vm-1", T0.plusSeconds(20)));
        Incident twoClears = incidentService.process(healthy("vm-1", T0.plusSeconds(30))).orElseThrow();
        assertEquals(IncidentStatus.ESCALATED, twoClears.status());
        assertNull(twoClears.closedAt());
        assertTrue(twoClears.isOpen());

        incidentService.process(phase1Down("vm-1", T0.plusSeconds(40)));

        // Now 3 consecutive healthy snapshots close the escalated incident.
        incidentService.process(healthy("vm-1", T0.plusSeconds(50)));
        incidentService.process(healthy("vm-1", T0.plusSeconds(60)));
        Incident closed = incidentService.process(healthy("vm-1", T0.plusSeconds(70))).orElseThrow();

        assertEquals(escalated.id(), closed.id());
        assertEquals(IncidentStatus.ESCALATED, closed.status());
        assertNotNull(closed.closedAt());
        assertFalse(closed.isOpen());
        assertTrue(closed.events().stream().anyMatch(e ->
                e.detail().contains("symptoms cleared after escalation")));
    }

    @Test
    void escalatedIncidentReevaluatesOnlyWhenDiagnosedRootCauseChanges() {
        incidentService.process(phase1Down("vm-1", T0));
        ActionCommand cmd = actionQueue.dispatchPendingForHost("vm-1").getFirst();
        QueuedAction completed = actionQueue.recordResult(
                new ActionResult(cmd.actionId(), false, "start failed", 100L, T0.plusSeconds(1))).orElseThrow();
        Incident escalated = incidentService.recordActionResult(completed).orElseThrow();
        assertEquals("mysql", escalated.rootCause());

        // Root cause changes from mysql to apache2 (mysql ACTIVE, apache2 FAILED).
        TelemetrySnapshot apacheFailed = new TelemetrySnapshot(
                "vm-1",
                T0.plusSeconds(20),
                List.of(
                        new ServiceStatus("apache2", ActiveState.FAILED, "failed", 1, T0.plusSeconds(20)),
                        new ServiceStatus("mysql", ActiveState.ACTIVE, "running", 0, T0.plusSeconds(20))),
                List.of(new HealthCheckResult(
                        "website", "http://localhost/health", 500, 10L, false, "HTTP 500", T0.plusSeconds(20))));

        Incident reevaluated = incidentService.process(apacheFailed).orElseThrow();
        assertEquals(escalated.id(), reevaluated.id());
        assertEquals("apache2", reevaluated.rootCause());
        assertEquals(IncidentStatus.ACTION_APPROVED, reevaluated.status());
        assertTrue(reevaluated.events().stream().anyMatch(e ->
                "DIAGNOSIS_CHANGED".equals(e.type())
                        && e.detail().contains("mysql")
                        && e.detail().contains("apache2")));
        assertEquals(2, actionQueue.findAll().size());
    }

    private static TelemetrySnapshot phase1Down(String hostId, Instant at) {
        return new TelemetrySnapshot(
                hostId,
                at,
                List.of(
                        new ServiceStatus("apache2", ActiveState.ACTIVE, "running", 0, at),
                        new ServiceStatus("mysql", ActiveState.INACTIVE, "dead", 0, at)),
                List.of(new HealthCheckResult(
                        "website", "http://localhost/health", 500, 25L, false, "HTTP 500", at)));
    }

    private static TelemetrySnapshot healthy(String hostId, Instant at) {
        return new TelemetrySnapshot(
                hostId,
                at,
                List.of(
                        new ServiceStatus("apache2", ActiveState.ACTIVE, "running", 0, at),
                        new ServiceStatus("mysql", ActiveState.ACTIVE, "running", 0, at)),
                List.of(new HealthCheckResult(
                        "website", "http://localhost/health", 200, 8L, true, null, at)));
    }
}
