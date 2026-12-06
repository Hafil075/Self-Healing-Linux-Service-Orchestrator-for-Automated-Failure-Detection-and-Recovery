package com.racpr.controller.incident;

import com.racpr.common.model.ActionCommand;
import com.racpr.common.model.TelemetrySnapshot;
import com.racpr.controller.config.PolicyProperties;
import com.racpr.controller.dependency.DependencyGraph;
import com.racpr.controller.detection.FailureDetector;
import com.racpr.controller.detection.Symptom;
import com.racpr.controller.diagnosis.Diagnosis;
import com.racpr.controller.diagnosis.DiagnosisEngine;
import com.racpr.controller.diagnosis.EvidenceItem;
import com.racpr.controller.policy.ActionCandidate;
import com.racpr.controller.policy.ActionHistory;
import com.racpr.controller.policy.GateEvaluation;
import com.racpr.controller.policy.IncidentContext;
import com.racpr.controller.policy.PolicyDecision;
import com.racpr.controller.policy.PolicyGuard;
import com.racpr.controller.recovery.ActionQueue;
import com.racpr.controller.risk.ActionCandidateGenerator;
import com.racpr.controller.risk.RecoveryOutcome;
import com.racpr.controller.risk.RiskEvaluator;
import com.racpr.controller.risk.ScoredAction;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Coordinates failure detection, diagnosis, policy gating, risk ranking, and action queueing per host.
 */
@Service
public class IncidentService {

    private final IncidentStore incidentStore;
    private final FailureDetector failureDetector;
    private final DiagnosisEngine diagnosisEngine;
    private final DependencyGraph dependencyGraph;
    private final Clock clock;
    private final ActionCandidateGenerator candidateGenerator;
    private final PolicyGuard policyGuard;
    private final RiskEvaluator riskEvaluator;
    private final ActionQueue actionQueue;
    private final ActionHistory actionHistory;
    private final PolicyProperties policyProperties;

    public IncidentService(
            IncidentStore incidentStore,
            FailureDetector failureDetector,
            DiagnosisEngine diagnosisEngine,
            DependencyGraph dependencyGraph,
            Clock clock) {
        this(incidentStore, failureDetector, diagnosisEngine, dependencyGraph, clock,
                null, null, null, null, null, null);
    }

    @Autowired
    public IncidentService(
            IncidentStore incidentStore,
            FailureDetector failureDetector,
            DiagnosisEngine diagnosisEngine,
            DependencyGraph dependencyGraph,
            Clock clock,
            ActionCandidateGenerator candidateGenerator,
            PolicyGuard policyGuard,
            RiskEvaluator riskEvaluator,
            ActionQueue actionQueue,
            ActionHistory actionHistory,
            PolicyProperties policyProperties) {
        this.incidentStore = Objects.requireNonNull(incidentStore, "incidentStore must not be null");
        this.failureDetector = Objects.requireNonNull(failureDetector, "failureDetector must not be null");
        this.diagnosisEngine = Objects.requireNonNull(diagnosisEngine, "diagnosisEngine must not be null");
        this.dependencyGraph = Objects.requireNonNull(dependencyGraph, "dependencyGraph must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.candidateGenerator = candidateGenerator;
        this.policyGuard = policyGuard;
        this.riskEvaluator = riskEvaluator;
        this.actionQueue = actionQueue;
        this.actionHistory = actionHistory;
        this.policyProperties = policyProperties;
    }

    /**
     * Evaluates a telemetry snapshot, records diagnosis/policy evidence, and enqueues at most one action.
     */
    public synchronized Optional<Incident> process(TelemetrySnapshot snapshot) {
        Objects.requireNonNull(snapshot, "snapshot must not be null");
        Instant now = clock.instant();

        List<Symptom> symptoms = failureDetector.detect(snapshot, dependencyGraph);
        Optional<Incident> existingOpen = incidentStore.findOpenByHost(snapshot.hostId());

        if (symptoms.isEmpty()) {
            if (existingOpen.isPresent()) {
                // Only verification may transition an incident to RESOLVED.
                Incident updated = existingOpen.get().appendEvent(
                        "SYMPTOMS_CLEARED",
                        "Symptoms cleared in latest telemetry snapshot; awaiting verification before resolution",
                        now);
                return Optional.of(incidentStore.save(updated));
            }
            return Optional.empty();
        }

        Diagnosis diagnosis = diagnosisEngine.diagnose(snapshot, dependencyGraph)
                .orElseThrow(() -> new IllegalStateException("Expected diagnosis when symptoms are present"));

        Incident incident = existingOpen.orElseGet(() -> openNewIncident(snapshot.hostId(), now));
        incident = incident.appendEvent(
                "SYMPTOMS_DETECTED",
                formatSymptoms(symptoms),
                now);
        incident = incident.appendEvent(
                "DIAGNOSIS_RECORDED",
                diagnosis.explanation() + " [confidence=" + diagnosis.confidence()
                        + ", likelyRootCause=" + diagnosis.likelyRootCause() + "]",
                now);
        for (EvidenceItem item : diagnosis.evidence()) {
            incident = incident.appendEvent(
                    "EVIDENCE",
                    item.source() + ": " + item.description(),
                    now);
        }

        IncidentStatus statusAfterDiagnosis = incident.status() == IncidentStatus.OPEN
                ? IncidentStatus.DIAGNOSED
                : incident.status();
        incident = incident.withDiagnosis(diagnosis.likelyRootCause(), diagnosis.confidence(), statusAfterDiagnosis);

        if (isPolicyPipelineConfigured()) {
            incident = evaluateAndDecideAction(incident, snapshot, diagnosis, now);
        }

        return Optional.of(incidentStore.save(incident));
    }

    private Incident evaluateAndDecideAction(
            Incident incident,
            TelemetrySnapshot snapshot,
            Diagnosis diagnosis,
            Instant now) {
        if (actionQueue.hasPendingForIncident(incident.id())) {
            return incident.appendEvent(
                    "ACTION_DEFERRED",
                    "An approved action is already pending or dispatched for incident '" + incident.id() + "'",
                    now);
        }

        IncidentContext context = new IncidentContext(incident, snapshot, diagnosis, dependencyGraph);
        List<ActionCandidate> candidates = candidateGenerator.generate(diagnosis, context);
        if (candidates.isEmpty()) {
            incident = incident.appendEvent(
                    "CANDIDATES_GENERATED",
                    "No recovery candidates generated (rootCause=" + diagnosis.likelyRootCause() + ")",
                    now);
            incident = incident.appendEvent(
                    "INCIDENT_ESCALATED",
                    "Escalated to administrator: no safe candidate actions generated",
                    now);
            return incident.withStatus(IncidentStatus.ESCALATED, now);
        }

        String candidateSummary = candidates.stream()
                .map(c -> c.type() + "(" + c.targetService() + ")")
                .collect(Collectors.joining(", "));
        incident = incident.appendEvent(
                "CANDIDATES_GENERATED",
                "Generated candidates: " + candidateSummary,
                now);

        List<PolicyDecision> decisions = policyGuard.evaluateAll(candidates, context);
        for (PolicyDecision decision : decisions) {
            ActionCandidate candidate = decision.candidate();
            for (GateEvaluation eval : decision.gateEvaluations()) {
                incident = incident.appendEvent(
                        "GATE_EVALUATED",
                        candidate.type() + "(" + candidate.targetService() + ") -> "
                                + eval.gateName() + " passed=" + eval.result().passed()
                                + " reason=" + eval.result().reason(),
                        now);
            }
        }

        RecoveryOutcome outcome = riskEvaluator.evaluate(decisions, context);
        if (outcome.escalate() || outcome.chosenAction().isEmpty()) {
            incident = incident.appendEvent(
                    "INCIDENT_ESCALATED",
                    "Escalated to administrator: no candidate passed all Policy Guard safety gates",
                    now);
            return incident.withStatus(IncidentStatus.ESCALATED, now);
        }

        ScoredAction chosen = outcome.chosenAction().get();
        ActionCandidate winner = chosen.candidate();
        ActionCommand command = new ActionCommand(
                UUID.randomUUID().toString(),
                snapshot.hostId(),
                winner.type(),
                winner.targetService(),
                Duration.ofSeconds(policyProperties.getActionTimeoutSeconds()));

        actionQueue.enqueue(command, incident.id());
        actionHistory.record(snapshot.hostId(), winner.targetService(), winner.type(), now);

        incident = incident.appendEvent(
                "ACTION_APPROVED",
                "Enqueued actionId=" + command.actionId() + " type=" + command.type()
                        + " target=" + command.targetService()
                        + " riskScore=" + String.format(java.util.Locale.ROOT, "%.4f", chosen.riskScore()),
                now);
        return incident.withStatus(IncidentStatus.ACTION_APPROVED, null);
    }

    private boolean isPolicyPipelineConfigured() {
        return candidateGenerator != null
                && policyGuard != null
                && riskEvaluator != null
                && actionQueue != null
                && actionHistory != null
                && policyProperties != null;
    }

    public List<Incident> listIncidents() {
        return incidentStore.findAll();
    }

    public Optional<Incident> getIncident(String id) {
        return incidentStore.findById(id);
    }

    private Incident openNewIncident(String hostId, Instant openedAt) {
        Incident opened = new Incident(
                UUID.randomUUID().toString(),
                hostId,
                IncidentStatus.OPEN,
                null,
                null,
                List.of(),
                openedAt,
                null);
        return opened.appendEvent("INCIDENT_OPENED", "Opened incident for host '" + hostId + "'", openedAt);
    }

    private String formatSymptoms(List<Symptom> symptoms) {
        return symptoms.stream()
                .map(s -> s.type() + ": " + s.detail())
                .collect(Collectors.joining("; "));
    }
}
