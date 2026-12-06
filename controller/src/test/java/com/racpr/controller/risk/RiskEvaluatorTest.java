package com.racpr.controller.risk;

import com.racpr.common.model.ActionType;
import com.racpr.common.model.ActiveState;
import com.racpr.common.model.ServiceStatus;
import com.racpr.common.model.TelemetrySnapshot;
import com.racpr.controller.config.PolicyProperties;
import com.racpr.controller.dependency.DependencyConfigLoader;
import com.racpr.controller.dependency.DependencyGraph;
import com.racpr.controller.detection.Symptom;
import com.racpr.controller.detection.SymptomType;
import com.racpr.controller.diagnosis.Confidence;
import com.racpr.controller.diagnosis.Diagnosis;
import com.racpr.controller.policy.ActionCandidate;
import com.racpr.controller.policy.GateEvaluation;
import com.racpr.controller.policy.GateResult;
import com.racpr.controller.policy.IncidentContext;
import com.racpr.controller.policy.PolicyDecision;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RiskEvaluatorTest {

    private static final Instant NOW = Instant.parse("2026-12-07T01:15:00Z");

    private final DependencyGraph graph = new DependencyConfigLoader().loadFromClasspath("dependencies.yml");
    private final ActionCandidateGenerator generator = new ActionCandidateGenerator();

    @Test
    void candidateGeneratorSkipsNullRootCauseAndGeneratesStartAndRestartCandidates() {
        TelemetrySnapshot snapshot = new TelemetrySnapshot(
                "vm-1",
                NOW,
                List.of(
                        new ServiceStatus("apache2", ActiveState.ACTIVE, "running", 0, NOW),
                        new ServiceStatus("mysql", ActiveState.INACTIVE, "dead", 0, NOW)),
                List.of());

        Diagnosis nullRoot = new Diagnosis(
                null, Confidence.LOW,
                List.of(new Symptom(SymptomType.HEALTH_CHECK_UNHEALTHY, "apache2", "website", "HTTP 500")),
                List.of(),
                "Application-level fault is likely");
        assertTrue(generator.generate(nullRoot, new IncidentContext(null, snapshot, nullRoot, graph)).isEmpty());

        Diagnosis mysqlRoot = new Diagnosis(
                "mysql", Confidence.HIGH,
                List.of(
                        new Symptom(SymptomType.HEALTH_CHECK_UNHEALTHY, "apache2", "website", "HTTP 500"),
                        new Symptom(SymptomType.SERVICE_INACTIVE, "mysql", null, "mysql INACTIVE")),
                List.of(),
                "mysql is the likely root cause");
        List<ActionCandidate> candidates =
                generator.generate(mysqlRoot, new IncidentContext(null, snapshot, mysqlRoot, graph));

        assertTrue(candidates.stream().anyMatch(c ->
                c.type() == ActionType.START_SERVICE && "mysql".equals(c.targetService())));
        assertTrue(candidates.stream().anyMatch(c ->
                c.type() == ActionType.RESTART_SERVICE && "apache2".equals(c.targetService())));
    }

    @Test
    void riskEvaluatorRanksOnlyApprovedCandidatesAndEscalatesWhenNonePass() {
        PolicyProperties props = new PolicyProperties();
        RiskEvaluator evaluator = new RiskEvaluator(props);

        TelemetrySnapshot snapshot = new TelemetrySnapshot("vm-1", NOW, List.of(), List.of());
        Diagnosis diagnosis = new Diagnosis(
                "mysql", Confidence.HIGH, List.of(), List.of(), "mysql is the likely root cause");
        IncidentContext ctx = new IncidentContext(null, snapshot, diagnosis, graph);

        ActionCandidate restartApache = new ActionCandidate("vm-1", ActionType.RESTART_SERVICE, "apache2", "r");
        ActionCandidate startMysql = new ActionCandidate("vm-1", ActionType.START_SERVICE, "mysql", "s");

        PolicyDecision failedLowBlast = new PolicyDecision(
                restartApache, false, List.of(new GateEvaluation("PermissionGate", GateResult.fail("denied"))));
        PolicyDecision passedStart = new PolicyDecision(
                startMysql, true, List.of(new GateEvaluation("PermissionGate", GateResult.pass("ok"))));

        RecoveryOutcome outcome = evaluator.evaluate(List.of(failedLowBlast, passedStart), ctx);
        assertFalse(outcome.escalate());
        assertEquals(1, outcome.rankedCandidates().size());
        assertEquals(startMysql, outcome.chosenAction().orElseThrow().candidate());

        RecoveryOutcome escalated = evaluator.evaluate(List.of(failedLowBlast), ctx);
        assertTrue(escalated.escalate());
        assertTrue(escalated.chosenAction().isEmpty());
    }
}
