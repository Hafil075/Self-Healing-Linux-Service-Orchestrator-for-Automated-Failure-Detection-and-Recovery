package com.racpr.controller.incident;

import com.racpr.common.model.ActionType;
import com.racpr.common.model.ActiveState;
import com.racpr.common.model.ServiceStatus;
import com.racpr.common.model.TelemetrySnapshot;
import com.racpr.controller.config.PolicyProperties;
import com.racpr.controller.dependency.DependencyConfigLoader;
import com.racpr.controller.dependency.DependencyGraph;
import com.racpr.controller.detection.FailureDetector;
import com.racpr.controller.diagnosis.DiagnosisEngine;
import com.racpr.controller.policy.ActionHistory;
import com.racpr.controller.policy.ImpactGate;
import com.racpr.controller.policy.PermissionGate;
import com.racpr.controller.policy.PolicyGuard;
import com.racpr.controller.policy.PreconditionGate;
import com.racpr.controller.policy.RateLimitGate;
import com.racpr.controller.policy.ReversibilityGate;
import com.racpr.controller.policy.WhitelistGate;
import com.racpr.controller.recovery.InMemoryActionQueue;
import com.racpr.controller.risk.ActionCandidateGenerator;
import com.racpr.controller.risk.RiskEvaluator;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IncidentServicePolicyTest {

    private static final Instant NOW = Instant.parse("2026-12-07T01:30:00Z");

    @Test
    void escalatesAndQueuesNothingWhenAllGeneratedCandidatesFailGates() {
        DependencyGraph graph = new DependencyConfigLoader().loadFromClasspath("dependencies.yml");
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);

        PolicyProperties strictPolicy = new PolicyProperties();
        strictPolicy.getWhitelist().setServices(List.of("apache2")); // mysql excluded from whitelist
        strictPolicy.getWhitelist().setActions(List.of(ActionType.START_SERVICE, ActionType.RESTART_SERVICE));
        strictPolicy.setAutoApprove(List.of(ActionType.START_SERVICE));
        strictPolicy.validate();

        ActionHistory history = new ActionHistory();
        PolicyGuard guard = new PolicyGuard(List.of(
                new WhitelistGate(strictPolicy),
                new PermissionGate(strictPolicy),
                new PreconditionGate(),
                new ReversibilityGate(strictPolicy),
                new ImpactGate(strictPolicy),
                new RateLimitGate(strictPolicy, history, clock)));

        InMemoryIncidentStore incidentStore = new InMemoryIncidentStore(10);
        InMemoryActionQueue actionQueue = new InMemoryActionQueue(10, clock);

        IncidentService service = new IncidentService(
                incidentStore,
                new FailureDetector(),
                new DiagnosisEngine(),
                graph,
                clock,
                new ActionCandidateGenerator(),
                guard,
                new RiskEvaluator(strictPolicy),
                actionQueue,
                history,
                strictPolicy);

        TelemetrySnapshot snapshot = new TelemetrySnapshot(
                "vm-1",
                NOW,
                List.of(
                        new ServiceStatus("apache2", ActiveState.ACTIVE, "running", 0, NOW),
                        new ServiceStatus("mysql", ActiveState.INACTIVE, "dead", 0, NOW)),
                List.of());

        Incident incident = service.process(snapshot).orElseThrow();

        assertEquals(IncidentStatus.ESCALATED, incident.status());
        assertTrue(actionQueue.findAll().isEmpty());
        assertTrue(incident.events().stream().anyMatch(e -> "CANDIDATES_GENERATED".equals(e.type())));
        assertTrue(incident.events().stream().anyMatch(e ->
                "GATE_EVALUATED".equals(e.type())
                        && e.detail().contains("WhitelistGate")
                        && e.detail().contains("passed=false")));
        assertTrue(incident.events().stream().anyMatch(e -> "INCIDENT_ESCALATED".equals(e.type())));
    }
}
