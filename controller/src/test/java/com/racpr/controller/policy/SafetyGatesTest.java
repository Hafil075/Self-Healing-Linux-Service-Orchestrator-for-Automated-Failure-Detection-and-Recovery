package com.racpr.controller.policy;

import com.racpr.common.model.ActionType;
import com.racpr.common.model.ActiveState;
import com.racpr.common.model.HealthCheckResult;
import com.racpr.common.model.ServiceStatus;
import com.racpr.common.model.TelemetrySnapshot;
import com.racpr.controller.config.PolicyProperties;
import com.racpr.controller.dependency.DependencyConfigLoader;
import com.racpr.controller.dependency.DependencyGraph;
import com.racpr.controller.diagnosis.Confidence;
import com.racpr.controller.diagnosis.Diagnosis;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SafetyGatesTest {

    private static final Instant NOW = Instant.parse("2026-12-07T01:10:00Z");

    private final DependencyConfigLoader loader = new DependencyConfigLoader();
    private final DependencyGraph defaultGraph = loader.loadFromClasspath("dependencies.yml");

    @Test
    void whitelistGatePassesWhitelistedAndFailsUnlistedActionOrService() {
        PolicyProperties props = defaultPolicy();
        WhitelistGate gate = new WhitelistGate(props);
        IncidentContext ctx = phase1Context(defaultGraph);

        GateResult ok = gate.evaluate(
                new ActionCandidate("vm-1", ActionType.START_SERVICE, "mysql", "start db"), ctx);
        assertTrue(ok.passed());

        GateResult badService = gate.evaluate(
                new ActionCandidate("vm-1", ActionType.START_SERVICE, "redis", "start unlisted"), ctx);
        assertFalse(badService.passed());
        assertTrue(badService.reason().contains("redis"), badService.reason());

        GateResult badAction = gate.evaluate(
                new ActionCandidate("vm-1", ActionType.DEEP_HEALTH_CHECK, "mysql", "unlisted action"), ctx);
        assertFalse(badAction.passed());
        assertTrue(badAction.reason().contains("DEEP_HEALTH_CHECK"), badAction.reason());
    }

    @Test
    void permissionGateAllowsAutoApprovedAndRejectsOthersWithClearReason() {
        PolicyProperties props = defaultPolicy();
        PermissionGate gate = new PermissionGate(props);
        IncidentContext ctx = phase1Context(defaultGraph);

        GateResult approved = gate.evaluate(
                new ActionCandidate("vm-1", ActionType.START_SERVICE, "mysql", "start db"), ctx);
        assertTrue(approved.passed());

        GateResult rejected = gate.evaluate(
                new ActionCandidate("vm-1", ActionType.RESTART_SERVICE, "apache2", "restart web"), ctx);
        assertFalse(rejected.passed());
        assertTrue(rejected.reason().contains("requires administrator approval"), rejected.reason());
    }

    @Test
    void preconditionGateValidatesStartTargetAndRefusesRestartWhenUpstreamDown() {
        PreconditionGate gate = new PreconditionGate();
        IncidentContext ctx = phase1Context(defaultGraph);

        GateResult startDown = gate.evaluate(
                new ActionCandidate("vm-1", ActionType.START_SERVICE, "mysql", "mysql down"), ctx);
        assertTrue(startDown.passed());

        GateResult startAlreadyActive = gate.evaluate(
                new ActionCandidate("vm-1", ActionType.START_SERVICE, "apache2", "apache already active"), ctx);
        assertFalse(startAlreadyActive.passed());
        assertTrue(startAlreadyActive.reason().contains("ACTIVE"), startAlreadyActive.reason());

        GateResult restartBlockedByMysql = gate.evaluate(
                new ActionCandidate("vm-1", ActionType.RESTART_SERVICE, "apache2", "website failing"), ctx);
        assertFalse(restartBlockedByMysql.passed());
        assertTrue(restartBlockedByMysql.reason().contains("mysql"), restartBlockedByMysql.reason());

        // When all upstreams are ACTIVE, RESTART_SERVICE passes PreconditionGate.
        TelemetrySnapshot healthyUpstreamSnapshot = new TelemetrySnapshot(
                "vm-1",
                NOW,
                List.of(
                        new ServiceStatus("apache2", ActiveState.FAILED, "failed", 1, NOW),
                        new ServiceStatus("mysql", ActiveState.ACTIVE, "running", 0, NOW)),
                List.of());
        IncidentContext healthyUpstreamCtx = new IncidentContext(
                null,
                healthyUpstreamSnapshot,
                new Diagnosis("apache2", Confidence.HIGH, List.of(), List.of(), "apache2 likely failed"),
                defaultGraph);
        GateResult restartAllowed = gate.evaluate(
                new ActionCandidate("vm-1", ActionType.RESTART_SERVICE, "apache2", "apache2 failed"),
                healthyUpstreamCtx);
        assertTrue(restartAllowed.passed());
    }

    @Test
    void reversibilityGateBlocksIrreversibleRestartOnlyWhenRequireReversibleIsTrue() {
        PolicyProperties props = defaultPolicy();
        ReversibilityGate permissive = new ReversibilityGate(props);
        IncidentContext ctx = phase1Context(defaultGraph);

        assertTrue(permissive.evaluate(
                new ActionCandidate("vm-1", ActionType.RESTART_SERVICE, "apache2", "restart"), ctx).passed());

        props.setRequireReversible(true);
        ReversibilityGate strict = new ReversibilityGate(props);

        assertTrue(strict.evaluate(
                new ActionCandidate("vm-1", ActionType.START_SERVICE, "mysql", "start"), ctx).passed());
        GateResult restartBlocked = strict.evaluate(
                new ActionCandidate("vm-1", ActionType.RESTART_SERVICE, "apache2", "restart"), ctx);
        assertFalse(restartBlocked.passed());
        assertTrue(restartBlocked.reason().toLowerCase().contains("irreversible"), restartBlocked.reason());
    }

    @Test
    void impactGateRejectsBlastRadiusAboveMaxBlastRadius() {
        DependencyGraph largeFanout = loader.load("""
                services:
                  s1: { dependsOn: [db], importance: medium }
                  s2: { dependsOn: [db], importance: medium }
                  s3: { dependsOn: [db], importance: medium }
                  db: { dependsOn: [], importance: critical }
                """);

        PolicyProperties props = defaultPolicy();
        props.setMaxBlastRadius(2);
        ImpactGate gate = new ImpactGate(props);
        IncidentContext ctx = phase1Context(largeFanout);

        GateResult okLeaf = gate.evaluate(
                new ActionCandidate("vm-1", ActionType.START_SERVICE, "s1", "leaf has blast 0"), ctx);
        assertTrue(okLeaf.passed());

        GateResult tooWide = gate.evaluate(
                new ActionCandidate("vm-1", ActionType.START_SERVICE, "db", "db has blast 3"), ctx);
        assertFalse(tooWide.passed());
        assertTrue(tooWide.reason().contains("3"), tooWide.reason());
        assertTrue(tooWide.reason().contains("2"), tooWide.reason());
    }

    @Test
    void rateLimitGateBlocksFourthActionWithinWindowAndResetsAfterWindow() {
        PolicyProperties props = defaultPolicy();
        ActionHistory history = new ActionHistory();
        Clock fixedNow = Clock.fixed(NOW, ZoneOffset.UTC);
        RateLimitGate gate = new RateLimitGate(props, history, fixedNow);
        IncidentContext ctx = phase1Context(defaultGraph);
        ActionCandidate candidate = new ActionCandidate("vm-1", ActionType.START_SERVICE, "mysql", "start");

        assertTrue(gate.evaluate(candidate, ctx).passed());
        history.record("vm-1", "mysql", ActionType.START_SERVICE, NOW.minusSeconds(120));
        history.record("vm-1", "mysql", ActionType.START_SERVICE, NOW.minusSeconds(60));
        assertTrue(gate.evaluate(candidate, ctx).passed());

        history.record("vm-1", "mysql", ActionType.START_SERVICE, NOW.minusSeconds(10));
        GateResult blocked = gate.evaluate(candidate, ctx);
        assertFalse(blocked.passed());
        assertTrue(blocked.reason().toLowerCase().contains("rate limit"), blocked.reason());

        // Advancing clock past 10 minutes makes the old entries expire from the window.
        Clock later = Clock.fixed(NOW.plusSeconds(11 * 60), ZoneOffset.UTC);
        RateLimitGate gateAfterWindow = new RateLimitGate(props, history, later);
        assertTrue(gateAfterWindow.evaluate(candidate, ctx).passed());
    }

    @Test
    void policyGuardEvaluatesAllGatesWithoutShortCircuiting() {
        PolicyProperties props = defaultPolicy();
        props.setRequireReversible(true);
        PolicyGuard guard = new PolicyGuard(List.of(
                new WhitelistGate(props),
                new PermissionGate(props),
                new PreconditionGate(),
                new ReversibilityGate(props),
                new ImpactGate(props),
                new RateLimitGate(props, new ActionHistory(), Clock.fixed(NOW, ZoneOffset.UTC))));

        ActionCandidate restartApache = new ActionCandidate("vm-1", ActionType.RESTART_SERVICE, "apache2", "test");
        PolicyDecision decision = guard.evaluate(restartApache, phase1Context(defaultGraph));

        assertFalse(decision.approved());
        assertEquals(6, decision.gateEvaluations().size());
        long failedGates = decision.gateEvaluations().stream().filter(e -> !e.result().passed()).count();
        assertEquals(3, failedGates);
    }

    private static PolicyProperties defaultPolicy() {
        PolicyProperties props = new PolicyProperties();
        props.getWhitelist().setServices(List.of("apache2", "mysql"));
        props.getWhitelist().setActions(List.of(ActionType.START_SERVICE, ActionType.RESTART_SERVICE));
        props.setAutoApprove(List.of(ActionType.START_SERVICE));
        props.validate();
        return props;
    }

    private static IncidentContext phase1Context(DependencyGraph graph) {
        TelemetrySnapshot snapshot = new TelemetrySnapshot(
                "vm-1",
                NOW,
                List.of(
                        new ServiceStatus("apache2", ActiveState.ACTIVE, "running", 0, NOW),
                        new ServiceStatus("mysql", ActiveState.INACTIVE, "dead", 0, NOW)),
                List.of(new HealthCheckResult(
                        "website", "http://localhost/health", 500, 30L, false, "HTTP 500", NOW)));
        Diagnosis diagnosis = new Diagnosis(
                "mysql", Confidence.HIGH, List.of(), List.of(), "mysql is the likely root cause");
        return new IncidentContext(null, snapshot, diagnosis, graph);
    }
}
