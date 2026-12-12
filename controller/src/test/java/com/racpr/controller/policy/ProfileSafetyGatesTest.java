package com.racpr.controller.policy;

import com.racpr.common.model.ActionType;
import com.racpr.common.model.ActiveState;
import com.racpr.common.model.ServiceStatus;
import com.racpr.common.model.TelemetrySnapshot;
import com.racpr.controller.config.PolicyProperties;
import com.racpr.controller.dependency.DependencyConfigLoader;
import com.racpr.controller.dependency.DependencyGraph;
import com.racpr.controller.diagnosis.Confidence;
import com.racpr.controller.diagnosis.Diagnosis;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProfileSafetyGatesTest {

    private static final Instant NOW = Instant.parse("2026-12-12T03:00:00Z");
    private final DependencyConfigLoader loader = new DependencyConfigLoader();

    @Test
    void whitelistGateAllowsWithoutProfileListAndEnforcesWhenProfileDeclaresAllowedActions() {
        DependencyGraph graph = loader.load("""
                services:
                  web-no-list:
                    dependsOn: []
                  db-start-only:
                    dependsOn: []
                    allowedActions: [START_SERVICE]
                """);

        PolicyProperties policy = new PolicyProperties();
        policy.getWhitelist().setServices(List.of("web-no-list", "db-start-only"));
        policy.getWhitelist().setActions(List.of(ActionType.START_SERVICE, ActionType.RESTART_SERVICE));
        policy.validate();

        WhitelistGate gate = new WhitelistGate(policy);
        IncidentContext ctx = context(graph);

        assertTrue(gate.evaluate(
                new ActionCandidate("vm-1", ActionType.RESTART_SERVICE, "web-no-list", "no profile list"), ctx).passed());

        assertTrue(gate.evaluate(
                new ActionCandidate("vm-1", ActionType.START_SERVICE, "db-start-only", "in both lists"), ctx).passed());

        GateResult blockedByProfile = gate.evaluate(
                new ActionCandidate("vm-1", ActionType.RESTART_SERVICE, "db-start-only", "in global only"), ctx);
        assertFalse(blockedByProfile.passed());
        assertTrue(blockedByProfile.reason().contains("service profile allowedActions"), blockedByProfile.reason());

        // When profile allows CLEAN_PATH but global whitelist does not, global whitelist fails.
        DependencyGraph cleanGraph = loader.load("""
                services:
                  web-clean:
                    allowedActions: [START_SERVICE, CLEAN_PATH]
                    diskMount: /var/lib/demo
                    diskThresholdPercent: 90
                """);
        policy.getWhitelist().setServices(List.of("web-clean"));
        GateResult blockedByGlobal = gate.evaluate(
                new ActionCandidate("vm-1", ActionType.CLEAN_PATH, "web-clean", "not in global"),
                context(cleanGraph));
        assertFalse(blockedByGlobal.passed());
        assertTrue(blockedByGlobal.reason().contains("policy.whitelist.actions"), blockedByGlobal.reason());
    }

    @Test
    void permissionGateEvaluatesRestartModesAndLeavesStartServiceUnchanged() {
        DependencyGraph graph = loader.load("""
                services:
                  svc-auto:
                    restart: auto
                  svc-never:
                    restart: never
                  svc-approval:
                    restart: approval
                """);

        PolicyProperties policy = new PolicyProperties();
        policy.getWhitelist().setServices(List.of("svc-auto", "svc-never", "svc-approval"));
        policy.getWhitelist().setActions(List.of(ActionType.START_SERVICE, ActionType.RESTART_SERVICE));
        policy.setAutoApprove(List.of(ActionType.START_SERVICE));
        policy.validate();

        PermissionGate gate = new PermissionGate(policy);
        IncidentContext ctx = context(graph);

        GateResult startPass = gate.evaluate(
                new ActionCandidate("vm-1", ActionType.START_SERVICE, "svc-never", "start"), ctx);
        assertTrue(startPass.passed());

        GateResult restartAuto = gate.evaluate(
                new ActionCandidate("vm-1", ActionType.RESTART_SERVICE, "svc-auto", "restart auto"), ctx);
        assertTrue(restartAuto.passed());
        assertTrue(restartAuto.reason().contains("auto-approved by profile"), restartAuto.reason());

        GateResult restartNever = gate.evaluate(
                new ActionCandidate("vm-1", ActionType.RESTART_SERVICE, "svc-never", "restart never"), ctx);
        assertFalse(restartNever.passed());
        assertTrue(restartNever.reason().contains("profile forbids restart"), restartNever.reason());

        GateResult restartApproval = gate.evaluate(
                new ActionCandidate("vm-1", ActionType.RESTART_SERVICE, "svc-approval", "restart approval"), ctx);
        assertFalse(restartApproval.passed());
        assertTrue(restartApproval.reason().contains("requires administrator approval"), restartApproval.reason());
    }

    private static IncidentContext context(DependencyGraph graph) {
        TelemetrySnapshot snapshot = new TelemetrySnapshot(
                "vm-1",
                NOW,
                List.of(new ServiceStatus("svc", ActiveState.ACTIVE, "running", 0, NOW)),
                List.of());
        Diagnosis diagnosis = new Diagnosis("svc", Confidence.HIGH, List.of(), List.of(), "test");
        return new IncidentContext(null, snapshot, diagnosis, graph);
    }
}
