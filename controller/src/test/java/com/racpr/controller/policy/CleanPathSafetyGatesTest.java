package com.racpr.controller.policy;

import com.racpr.common.model.ActionType;
import com.racpr.common.model.ActiveState;
import com.racpr.common.model.DiskUsage;
import com.racpr.common.model.ServiceStatus;
import com.racpr.common.model.TelemetrySnapshot;
import com.racpr.controller.config.PolicyProperties;
import com.racpr.controller.dependency.DependencyConfigLoader;
import com.racpr.controller.dependency.DependencyGraph;
import com.racpr.controller.diagnosis.Confidence;
import com.racpr.controller.diagnosis.Diagnosis;
import com.racpr.controller.diagnosis.FailureClass;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CleanPathSafetyGatesTest {

    private static final Instant NOW = Instant.parse("2026-12-13T11:00:00Z");

    private final DependencyConfigLoader loader = new DependencyConfigLoader();
    private final ActionCandidate cleanDemoWeb =
            new ActionCandidate("vm-1", ActionType.CLEAN_PATH, "demo-web", "disk full");

    @Test
    void evaluatesWhitelistPermissionPreconditionReversibilityImpactAndRateLimitForCleanPath() {
        DependencyGraph graph = loader.loadFromClasspath("dependencies-arch.yml");
        PolicyProperties policy = basePolicy();

        // 1. WhitelistGate
        WhitelistGate whitelistGate = new WhitelistGate(policy);
        assertTrue(whitelistGate.evaluate(cleanDemoWeb, ctx(graph, fullDiskSnapshot())).passed());

        policy.getWhitelist().setActions(List.of(ActionType.START_SERVICE, ActionType.RESTART_SERVICE));
        GateResult noGlobalClean = whitelistGate.evaluate(cleanDemoWeb, ctx(graph, fullDiskSnapshot()));
        assertFalse(noGlobalClean.passed());
        assertTrue(noGlobalClean.reason().contains("policy.whitelist.actions"), noGlobalClean.reason());
        policy.getWhitelist().setActions(List.of(ActionType.START_SERVICE, ActionType.RESTART_SERVICE, ActionType.CLEAN_PATH));

        // 2. PermissionGate: fails without CLEAN_PATH in autoApprove, passes when included
        PermissionGate permissionGate = new PermissionGate(policy);
        GateResult approvalRequired = permissionGate.evaluate(cleanDemoWeb, ctx(graph, fullDiskSnapshot()));
        assertFalse(approvalRequired.passed());
        assertTrue(approvalRequired.reason().contains("requires administrator approval"), approvalRequired.reason());

        policy.setAutoApprove(List.of(ActionType.START_SERVICE, ActionType.CLEAN_PATH));
        assertTrue(permissionGate.evaluate(cleanDemoWeb, ctx(graph, fullDiskSnapshot())).passed());

        // 3. PreconditionGate: requires diskMount + active DISK_PRESSURE in current snapshot
        PreconditionGate preconditionGate = new PreconditionGate();
        assertTrue(preconditionGate.evaluate(cleanDemoWeb, ctx(graph, fullDiskSnapshot())).passed());

        GateResult belowThreshold = preconditionGate.evaluate(
                cleanDemoWeb,
                ctx(graph, diskSnapshot("/var/lib/racpr-demo", 1000L, 500L)));
        assertFalse(belowThreshold.passed());
        assertTrue(belowThreshold.reason().contains("DISK_PRESSURE"), belowThreshold.reason());

        GateResult missingDisk = preconditionGate.evaluate(
                cleanDemoWeb,
                ctx(graph, new TelemetrySnapshot("vm-1", NOW, List.of(), List.of(), List.of())));
        assertFalse(missingDisk.passed());
        assertTrue(missingDisk.reason().contains("DISK_PRESSURE"), missingDisk.reason());

        DependencyGraph noMountGraph = loader.load("""
                services:
                  demo-web:
                    dependsOn: []
                """);
        GateResult missingProfileMount = preconditionGate.evaluate(cleanDemoWeb, ctx(noMountGraph, fullDiskSnapshot()));
        assertFalse(missingProfileMount.passed());
        assertTrue(missingProfileMount.reason().contains("diskMount"), missingProfileMount.reason());

        // 4. ReversibilityGate: CLEAN_PATH is irreversible
        assertFalse(ReversibilityGate.isReversible(ActionType.CLEAN_PATH));
        ReversibilityGate reversibilityGate = new ReversibilityGate(policy);
        assertTrue(reversibilityGate.evaluate(cleanDemoWeb, ctx(graph, fullDiskSnapshot())).passed());
        policy.setRequireReversible(true);
        GateResult irreversibleBlocked = reversibilityGate.evaluate(cleanDemoWeb, ctx(graph, fullDiskSnapshot()));
        assertFalse(irreversibleBlocked.passed());
        assertTrue(irreversibleBlocked.reason().contains("irreversible"), irreversibleBlocked.reason());
        policy.setRequireReversible(false);

        // 5. ImpactGate: blast radius = transitiveDownstream(target)
        DependencyGraph fanoutGraph = loader.load("""
                services:
                  demo-web:
                    diskMount: /var/lib/racpr-demo
                    diskThresholdPercent: 90
                  downstream1:
                    dependsOn: [demo-web]
                  downstream2:
                    dependsOn: [demo-web]
                """);
        policy.setMaxBlastRadius(1);
        ImpactGate impactGate = new ImpactGate(policy);
        GateResult blastBlocked = impactGate.evaluate(cleanDemoWeb, ctx(fanoutGraph, fullDiskSnapshot()));
        assertFalse(blastBlocked.passed());
        assertTrue(blastBlocked.reason().toLowerCase(java.util.Locale.ROOT).contains("blast radius"),
                blastBlocked.reason());

        // 6. RateLimitGate
        ActionHistory history = new ActionHistory();
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        RateLimitGate rateLimitGate = new RateLimitGate(policy, history, clock);
        for (int i = 0; i < 3; i++) {
            assertTrue(rateLimitGate.evaluate(cleanDemoWeb, ctx(graph, fullDiskSnapshot())).passed());
            history.record("vm-1", "demo-web", ActionType.CLEAN_PATH, NOW.plusSeconds(i));
        }
        GateResult rateBlocked = rateLimitGate.evaluate(cleanDemoWeb, ctx(graph, fullDiskSnapshot()));
        assertFalse(rateBlocked.passed());
        assertTrue(rateBlocked.reason().contains("Rate limit exceeded"), rateBlocked.reason());
    }

    private PolicyProperties basePolicy() {
        PolicyProperties policy = new PolicyProperties();
        policy.getWhitelist().setServices(List.of("demo-web", "racpr-mariadb"));
        policy.getWhitelist().setActions(List.of(ActionType.START_SERVICE, ActionType.RESTART_SERVICE, ActionType.CLEAN_PATH));
        policy.setAutoApprove(List.of(ActionType.START_SERVICE));
        policy.validate();
        return policy;
    }

    private static IncidentContext ctx(DependencyGraph graph, TelemetrySnapshot snapshot) {
        Diagnosis diagnosis = new Diagnosis(
                "demo-web", Confidence.HIGH, List.of(), List.of(), "disk pressure likely", FailureClass.DISK_PRESSURE);
        return new IncidentContext(null, snapshot, diagnosis, graph);
    }

    private static TelemetrySnapshot fullDiskSnapshot() {
        return diskSnapshot("/var/lib/racpr-demo", 1000L, 950L);
    }

    private static TelemetrySnapshot diskSnapshot(String mount, long total, long used) {
        return new TelemetrySnapshot(
                "vm-1",
                NOW,
                List.of(
                        new ServiceStatus("demo-web", ActiveState.ACTIVE, "running", 0, NOW),
                        new ServiceStatus("racpr-mariadb", ActiveState.ACTIVE, "running", 0, NOW)),
                List.of(),
                List.of(new DiskUsage(mount, total, used)));
    }
}
