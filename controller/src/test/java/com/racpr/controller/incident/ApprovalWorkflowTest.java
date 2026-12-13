package com.racpr.controller.incident;

import com.racpr.common.model.ActionCommand;
import com.racpr.common.model.ActionResult;
import com.racpr.common.model.ActionType;
import com.racpr.common.model.ActiveState;
import com.racpr.common.model.DiskUsage;
import com.racpr.common.model.HealthCheckResult;
import com.racpr.common.model.ServiceStatus;
import com.racpr.common.model.TelemetrySnapshot;
import com.racpr.controller.audit.AuditEntry;
import com.racpr.controller.audit.AuditLog;
import com.racpr.controller.config.PolicyProperties;
import com.racpr.controller.dependency.DependencyConfigLoader;
import com.racpr.controller.dependency.DependencyGraph;
import com.racpr.controller.detection.FailureDetector;
import com.racpr.controller.diagnosis.DiagnosisEngine;
import com.racpr.controller.diagnosis.HealthStreakTracker;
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
import com.racpr.controller.telemetry.InMemoryTelemetryStore;
import com.racpr.controller.verification.VerificationManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ApprovalWorkflowTest {

    private static final Instant T0 = Instant.parse("2026-12-13T12:00:00Z");

    private DependencyGraph archGraph;
    private PolicyProperties policy;
    private MutableClock clock;
    private InMemoryIncidentStore incidentStore;
    private InMemoryTelemetryStore telemetryStore;
    private InMemoryActionQueue actionQueue;
    private RecordingAuditLog auditLog;
    private IncidentService incidentService;

    @BeforeEach
    void setUp() {
        archGraph = new DependencyConfigLoader().loadFromClasspath("dependencies-arch.yml");
        policy = new PolicyProperties();
        policy.getWhitelist().setServices(List.of("demo-web", "racpr-mariadb"));
        policy.getWhitelist().setActions(List.of(
                ActionType.START_SERVICE, ActionType.RESTART_SERVICE, ActionType.CLEAN_PATH));
        policy.setAutoApprove(List.of(ActionType.START_SERVICE));
        policy.getApproval().setTimeoutMinutes(30);
        policy.getVerification().setWindowSeconds(30);
        policy.getVerification().setTimeoutSeconds(60);
        policy.validate();

        clock = new MutableClock(T0);
        incidentStore = new InMemoryIncidentStore(100);
        telemetryStore = new InMemoryTelemetryStore(100);
        ActionHistory history = new ActionHistory();
        PolicyGuard guard = new PolicyGuard(List.of(
                new WhitelistGate(policy),
                new PermissionGate(policy),
                new PreconditionGate(),
                new ReversibilityGate(policy),
                new ImpactGate(policy),
                new RateLimitGate(policy, history, clock)));
        actionQueue = new InMemoryActionQueue(100, clock);
        VerificationManager verificationManager = new VerificationManager(policy, clock);
        auditLog = new RecordingAuditLog();

        incidentService = new IncidentService(
                incidentStore,
                new FailureDetector(),
                new DiagnosisEngine(),
                archGraph,
                clock,
                new ActionCandidateGenerator(),
                guard,
                new RiskEvaluator(policy),
                actionQueue,
                history,
                policy,
                verificationManager,
                new HealthStreakTracker(),
                telemetryStore,
                auditLog);
    }

    @Test
    void cleanPathPendingApprovalThenApproveExecutesVerifiesAndResolves() {
        TelemetrySnapshot diskFull = diskSnapshot("vm-app-1", T0, 950L, true);
        telemetryStore.save(diskFull);

        Incident pending = incidentService.process(diskFull).orElseThrow();
        assertEquals(IncidentStatus.PENDING_APPROVAL, pending.status());
        assertNotNull(pending.pendingAction());
        assertEquals(ActionType.CLEAN_PATH, pending.pendingAction().type());
        assertEquals("demo-web", pending.pendingAction().targetService());
        assertTrue(actionQueue.findByHost("vm-app-1").isEmpty());

        // Subsequent snapshot while PENDING_APPROVAL records SNAPSHOT_OBSERVED only
        clock.advanceSeconds(5);
        TelemetrySnapshot stillFull = diskSnapshot("vm-app-1", clock.instant(), 960L, true);
        telemetryStore.save(stillFull);
        Incident observed = incidentService.process(stillFull).orElseThrow();
        assertEquals(IncidentStatus.PENDING_APPROVAL, observed.status());
        assertEquals("SNAPSHOT_OBSERVED", observed.events().getLast().type());
        assertTrue(actionQueue.findByHost("vm-app-1").isEmpty());

        // Administrator approves with comment -> enqueues CLEAN_PATH
        clock.advanceSeconds(5);
        ApprovalOutcome approved = incidentService.approve(pending.id(), "clean logs approved");
        assertEquals(ApprovalOutcome.Status.APPROVED, approved.status());
        assertEquals(IncidentStatus.ACTION_APPROVED, approved.incident().status());
        assertNull(approved.incident().pendingAction());
        assertTrue(approved.incident().events().stream().anyMatch(e ->
                "APPROVAL_GRANTED".equals(e.type()) && e.detail().contains("clean logs approved")));

        // Double approve -> CONFLICT
        ApprovalOutcome doubleApprove = incidentService.approve(pending.id(), "twice");
        assertEquals(ApprovalOutcome.Status.CONFLICT, doubleApprove.status());

        // Agent executes and posts ActionResult -> VERIFYING -> healthy snapshots -> RESOLVED
        ActionCommand cmd = actionQueue.dispatchPendingForHost("vm-app-1").getFirst();
        assertEquals(ActionType.CLEAN_PATH, cmd.type());
        clock.advanceSeconds(2);
        QueuedAction completed = actionQueue.recordResult(
                new ActionResult(cmd.actionId(), true, "freed 10 MiB", 50L, clock.instant())).orElseThrow();
        incidentService.recordActionResult(completed);

        clock.advanceSeconds(1);
        incidentService.process(diskSnapshot("vm-app-1", clock.instant(), 300L, true));
        clock.advanceSeconds(31);
        Incident resolved = incidentService.process(diskSnapshot("vm-app-1", clock.instant(), 250L, true)).orElseThrow();
        assertEquals(IncidentStatus.RESOLVED, resolved.status());
        assertTrue(resolved.events().stream().anyMatch(e -> "VERIFICATION_PASSED".equals(e.type())));

        // Audit trail has admin actor for APPROVAL_* and system for rest
        assertTrue(auditLog.entries.stream().anyMatch(a ->
                "APPROVAL_GRANTED".equals(a.type()) && "admin".equals(a.actor())));
        assertTrue(auditLog.entries.stream().anyMatch(a ->
                "ACTION_APPROVED".equals(a.type()) && "system".equals(a.actor())));
    }

    @Test
    void rejectPendingApprovalTransitionsToEscalatedWithComment() {
        TelemetrySnapshot diskFull = diskSnapshot("vm-rej-1", T0, 950L, true);
        telemetryStore.save(diskFull);
        Incident pending = incidentService.process(diskFull).orElseThrow();
        assertEquals(IncidentStatus.PENDING_APPROVAL, pending.status());

        ApprovalOutcome rejected = incidentService.reject(pending.id(), "defer until maintenance");
        assertEquals(ApprovalOutcome.Status.REJECTED, rejected.status());
        assertEquals(IncidentStatus.ESCALATED, rejected.incident().status());
        assertNull(rejected.incident().pendingAction());
        assertTrue(rejected.incident().events().stream().anyMatch(e ->
                "APPROVAL_REJECTED".equals(e.type()) && e.detail().contains("defer until maintenance")));
        assertTrue(actionQueue.findByHost("vm-rej-1").isEmpty());
    }

    @Test
    void approveAfterDiskDroppedBelowThresholdFailsPreconditionGateAndEscalates() {
        TelemetrySnapshot diskFull = diskSnapshot("vm-pre-1", T0, 950L, true);
        telemetryStore.save(diskFull);
        Incident pending = incidentService.process(diskFull).orElseThrow();
        assertEquals(IncidentStatus.PENDING_APPROVAL, pending.status());

        // Latest snapshot now shows disk healthy (50% < 90%)
        clock.advanceSeconds(10);
        TelemetrySnapshot diskNowOk = diskSnapshot("vm-pre-1", clock.instant(), 500L, true);
        telemetryStore.save(diskNowOk);
        incidentService.process(diskNowOk);

        ApprovalOutcome outcome = incidentService.approve(pending.id(), "approve late");
        assertEquals(ApprovalOutcome.Status.GATE_FAILED, outcome.status());
        assertEquals(List.of("PreconditionGate"), outcome.failedGates());
        assertEquals(IncidentStatus.ESCALATED, outcome.incident().status());
        assertTrue(outcome.incident().events().stream().anyMatch(e ->
                "INCIDENT_ESCALATED".equals(e.type()) && e.detail().contains("PreconditionGate")));
        assertTrue(actionQueue.findByHost("vm-pre-1").isEmpty());
    }

    @Test
    void hangWithRestartApprovalFollowsPendingApprovalApproveVerifyResolveFlow() {
        String host = "vm-hang-approval";
        Incident latest = null;
        for (int i = 0; i < 3; i++) {
            clock.advanceSeconds(1);
            TelemetrySnapshot snap = webUnhealthySnapshot(host, clock.instant());
            telemetryStore.save(snap);
            latest = incidentService.process(snap).orElseThrow();
        }
        assertNotNull(latest);
        assertEquals(IncidentStatus.PENDING_APPROVAL, latest.status());
        assertEquals(ActionType.RESTART_SERVICE, latest.pendingAction().type());
        assertEquals("demo-web", latest.pendingAction().targetService());
        assertTrue(actionQueue.findByHost(host).isEmpty());

        ApprovalOutcome approved = incidentService.approve(latest.id(), "restart allowed");
        assertEquals(ApprovalOutcome.Status.APPROVED, approved.status());
        ActionCommand cmd = actionQueue.dispatchPendingForHost(host).getFirst();
        assertEquals(ActionType.RESTART_SERVICE, cmd.type());

        clock.advanceSeconds(1);
        QueuedAction done = actionQueue.recordResult(
                new ActionResult(cmd.actionId(), true, "restarted", 100L, clock.instant())).orElseThrow();
        incidentService.recordActionResult(done);

        clock.advanceSeconds(1);
        incidentService.process(healthySnapshot(host, clock.instant()));
        clock.advanceSeconds(31);
        Incident resolved = incidentService.process(healthySnapshot(host, clock.instant())).orElseThrow();
        assertEquals(IncidentStatus.RESOLVED, resolved.status());
    }

    @Test
    void databaseDownNeverMarksDemoWebRestartApprovable() {
        TelemetrySnapshot dbDown = new TelemetrySnapshot(
                "vm-db-down",
                T0,
                List.of(
                        new ServiceStatus("demo-web", ActiveState.ACTIVE, "running", 0, T0),
                        new ServiceStatus("racpr-mariadb", ActiveState.INACTIVE, "dead", 0, T0)),
                List.of(new HealthCheckResult("website", "http://localhost:8088/", 500, 10L, false, "HTTP 500", T0)));
        telemetryStore.save(dbDown);

        Incident incident = incidentService.process(dbDown).orElseThrow();
        assertEquals(IncidentStatus.ACTION_APPROVED, incident.status());
        assertNull(incident.pendingAction());

        List<QueuedAction> queued = actionQueue.findByHost("vm-db-down");
        assertEquals(1, queued.size());
        assertEquals(ActionType.START_SERVICE, queued.getFirst().command().type());
        assertEquals("racpr-mariadb", queued.getFirst().command().targetService());

        // Even if someone tries to call /approve, status is not PENDING_APPROVAL -> CONFLICT
        ApprovalOutcome approveAttempt = incidentService.approve(incident.id(), "force");
        assertEquals(ApprovalOutcome.Status.CONFLICT, approveAttempt.status());
    }

    @Test
    void pendingApprovalExpiresAfterTimeoutOnSnapshotAndScheduledSweep() {
        // Case 1: Expires on snapshot arrival
        TelemetrySnapshot snap1 = diskSnapshot("vm-exp-1", T0, 950L, true);
        telemetryStore.save(snap1);
        Incident p1 = incidentService.process(snap1).orElseThrow();
        assertEquals(IncidentStatus.PENDING_APPROVAL, p1.status());

        clock.advanceSeconds(31 * 60L);
        TelemetrySnapshot snapLater = diskSnapshot("vm-exp-1", clock.instant(), 950L, true);
        telemetryStore.save(snapLater);
        Incident expiredOnSnap = incidentService.process(snapLater).orElseThrow();
        assertEquals(IncidentStatus.ESCALATED, expiredOnSnap.status());
        assertTrue(expiredOnSnap.events().stream().anyMatch(e -> "APPROVAL_EXPIRED".equals(e.type())));

        // Case 2: Expires via scheduled check
        TelemetrySnapshot snap2 = diskSnapshot("vm-exp-2", clock.instant(), 950L, true);
        telemetryStore.save(snap2);
        Incident p2 = incidentService.process(snap2).orElseThrow();
        assertEquals(IncidentStatus.PENDING_APPROVAL, p2.status());

        clock.advanceSeconds(30 * 60L);
        int swept = incidentService.expirePendingApprovals();
        assertEquals(1, swept);
        Incident expiredOnSweep = incidentStore.findById(p2.id()).orElseThrow();
        assertEquals(IncidentStatus.ESCALATED, expiredOnSweep.status());
        assertTrue(expiredOnSweep.events().stream().anyMatch(e -> "APPROVAL_EXPIRED".equals(e.type())));

        // Unknown ID returns NOT_FOUND
        assertEquals(ApprovalOutcome.Status.NOT_FOUND, incidentService.approve("unknown-id", "x").status());
        assertEquals(ApprovalOutcome.Status.NOT_FOUND, incidentService.reject("unknown-id", "x").status());
    }

    private static TelemetrySnapshot diskSnapshot(String hostId, Instant at, long usedBytes, boolean webHealthy) {
        return new TelemetrySnapshot(
                hostId,
                at,
                List.of(
                        new ServiceStatus("demo-web", ActiveState.ACTIVE, "running", 0, at),
                        new ServiceStatus("racpr-mariadb", ActiveState.ACTIVE, "running", 0, at)),
                List.of(new HealthCheckResult(
                        "website", "http://localhost:8088/", webHealthy ? 200 : 500, 10L, webHealthy, null, at)),
                List.of(new DiskUsage("/var/lib/racpr-demo", 1000L, usedBytes)));
    }

    private static TelemetrySnapshot webUnhealthySnapshot(String hostId, Instant at) {
        return new TelemetrySnapshot(
                hostId,
                at,
                List.of(
                        new ServiceStatus("demo-web", ActiveState.ACTIVE, "running", 0, at),
                        new ServiceStatus("racpr-mariadb", ActiveState.ACTIVE, "running", 0, at)),
                List.of(new HealthCheckResult(
                        "website", "http://localhost:8088/", 500, 20L, false, "HTTP 500", at)));
    }

    private static TelemetrySnapshot healthySnapshot(String hostId, Instant at) {
        return new TelemetrySnapshot(
                hostId,
                at,
                List.of(
                        new ServiceStatus("demo-web", ActiveState.ACTIVE, "running", 0, at),
                        new ServiceStatus("racpr-mariadb", ActiveState.ACTIVE, "running", 0, at)),
                List.of(new HealthCheckResult(
                        "website", "http://localhost:8088/", 200, 10L, true, null, at)));
    }

    private static final class RecordingAuditLog implements AuditLog {
        private final List<AuditEntry> entries = new CopyOnWriteArrayList<>();

        @Override
        public void record(AuditEntry entry) {
            entries.add(entry);
        }

        @Override
        public List<AuditEntry> tail(int limit) {
            return List.copyOf(entries);
        }
    }

    private static final class MutableClock extends Clock {
        private Instant current;

        private MutableClock(Instant initial) {
            this.current = initial;
        }

        void advanceSeconds(long seconds) {
            current = current.plusSeconds(seconds);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return current;
        }
    }
}
