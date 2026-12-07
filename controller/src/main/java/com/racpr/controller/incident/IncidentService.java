package com.racpr.controller.incident;

import com.racpr.common.model.ActionCommand;
import com.racpr.common.model.ActionResult;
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
import com.racpr.controller.recovery.QueuedAction;
import com.racpr.controller.risk.ActionCandidateGenerator;
import com.racpr.controller.risk.RecoveryOutcome;
import com.racpr.controller.risk.RiskEvaluator;
import com.racpr.controller.risk.ScoredAction;
import com.racpr.controller.verification.VerificationManager;
import com.racpr.controller.verification.VerificationOutcome;
import com.racpr.controller.verification.VerificationStatus;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * Coordinates failure detection, diagnosis, policy gating, action queueing, verification, and escalation.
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
    private final VerificationManager verificationManager;

    private final ConcurrentHashMap<String, Set<String>> incidentHealthTargets = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Integer> consecutiveClearSnapshots = new ConcurrentHashMap<>();

    public IncidentService(
            IncidentStore incidentStore,
            FailureDetector failureDetector,
            DiagnosisEngine diagnosisEngine,
            DependencyGraph dependencyGraph,
            Clock clock) {
        this(incidentStore, failureDetector, diagnosisEngine, dependencyGraph, clock,
                null, null, null, null, null, null, null);
    }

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
        this(incidentStore, failureDetector, diagnosisEngine, dependencyGraph, clock,
                candidateGenerator, policyGuard, riskEvaluator, actionQueue, actionHistory, policyProperties, null);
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
            PolicyProperties policyProperties,
            VerificationManager verificationManager) {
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
        this.verificationManager = verificationManager;
    }

    /**
     * Records an agent's {@link ActionResult} on the linked incident and transitions lifecycle state.
     */
    public synchronized Optional<Incident> recordActionResult(QueuedAction completedAction) {
        if (completedAction == null || completedAction.incidentId() == null || completedAction.result() == null) {
            return Optional.empty();
        }
        Optional<Incident> found = incidentStore.findById(completedAction.incidentId());
        if (found.isEmpty()) {
            return Optional.empty();
        }

        Incident incident = found.get();
        ActionResult result = completedAction.result();
        Instant now = clock.instant();

        incident = incident.appendEvent(
                "ACTION_RESULT",
                "actionId=" + result.actionId()
                        + " success=" + result.success()
                        + " durationMs=" + result.durationMs()
                        + " summary=" + result.summary(),
                now);

        if (result.success()) {
            incident = incident.withStatus(IncidentStatus.ACTION_EXECUTED, null);
            incident = incident.appendEvent(
                    "ACTION_EXECUTED",
                    "Executed " + completedAction.command().type() + "("
                            + completedAction.command().targetService() + ")",
                    now);
            incident = incident.withStatus(IncidentStatus.VERIFYING, null);

            long windowSeconds = policyProperties != null ? policyProperties.getVerification().getWindowSeconds() : 30;
            long timeoutSeconds = policyProperties != null ? policyProperties.getVerification().getTimeoutSeconds() : 60;
            incident = incident.appendEvent(
                    "VERIFICATION_STARTED",
                    "Started verification (windowSeconds=" + windowSeconds + ", timeoutSeconds=" + timeoutSeconds + ")",
                    now);

            if (verificationManager != null) {
                Set<String> targets = incidentHealthTargets.getOrDefault(incident.id(), Set.of());
                verificationManager.startVerification(
                        incident.id(),
                        completedAction.command(),
                        targets,
                        result.finishedAt());
            }
        } else {
            incident = incident.appendEvent(
                    "ACTION_FAILED",
                    "Action " + completedAction.command().type() + "("
                            + completedAction.command().targetService() + ") failed: " + result.summary(),
                    now);
            incident = incident.appendEvent(
                    "INCIDENT_ESCALATED",
                    "Escalated to administrator after action execution failed (no automatic retry)",
                    now);
            incident = incident.withStatus(IncidentStatus.ESCALATED, null);
            consecutiveClearSnapshots.put(incident.id(), 0);
        }

        return Optional.of(incidentStore.save(incident));
    }

    /**
     * Evaluates a telemetry snapshot, enforcing in-flight guards, verification windows, and escalation lifecycle.
     */
    public synchronized Optional<Incident> process(TelemetrySnapshot snapshot) {
        Objects.requireNonNull(snapshot, "snapshot must not be null");
        Instant now = clock.instant();
        Instant observationTime = resolveObservationTime(snapshot, now);

        Optional<Incident> existingOpen = incidentStore.findOpenByHost(snapshot.hostId());

        // Task 2: In-flight guard while ACTION_EXECUTED, VERIFYING, or any action is PENDING/DISPATCHED.
        if (existingOpen.isPresent()) {
            Incident current = existingOpen.get();
            if (current.status() == IncidentStatus.ACTION_EXECUTED
                    || current.status() == IncidentStatus.VERIFYING) {
                return Optional.of(handlePostExecutionSnapshot(current, snapshot, observationTime));
            }
            if (actionQueue != null && actionQueue.hasPendingForIncident(current.id())) {
                Incident updated = current.appendEvent(
                        "SNAPSHOT_OBSERVED",
                        "Observed snapshot at " + observationTime + " while action is in-flight",
                        observationTime);
                return Optional.of(incidentStore.save(updated));
            }
        }

        List<Symptom> symptoms = failureDetector.detect(snapshot, dependencyGraph);

        // Task 4: Escalated incident lifecycle.
        if (existingOpen.isPresent() && existingOpen.get().status() == IncidentStatus.ESCALATED) {
            return Optional.of(handleEscalatedSnapshot(existingOpen.get(), snapshot, symptoms, observationTime));
        }

        if (symptoms.isEmpty()) {
            if (existingOpen.isPresent()) {
                // Only verification may transition an incident to RESOLVED.
                Incident updated = existingOpen.get().appendEvent(
                        "SYMPTOMS_CLEARED",
                        "Symptoms cleared in latest telemetry snapshot; awaiting verification before resolution",
                        observationTime);
                return Optional.of(incidentStore.save(updated));
            }
            return Optional.empty();
        }

        Diagnosis diagnosis = diagnosisEngine.diagnose(snapshot, dependencyGraph)
                .orElseThrow(() -> new IllegalStateException("Expected diagnosis when symptoms are present"));

        Incident incident = existingOpen.orElseGet(() -> openNewIncident(snapshot.hostId(), observationTime));
        recordIncidentHealthTargets(incident.id(), symptoms);
        consecutiveClearSnapshots.put(incident.id(), 0);

        incident = recordSymptomsAndDiagnosis(incident, symptoms, diagnosis, observationTime);

        if (isPolicyPipelineConfigured()) {
            incident = evaluateAndDecideAction(incident, snapshot, diagnosis, observationTime);
        }

        return Optional.of(incidentStore.save(incident));
    }

    private Incident handlePostExecutionSnapshot(
            Incident current,
            TelemetrySnapshot snapshot,
            Instant observationTime) {
        Incident updated = current.appendEvent(
                "SNAPSHOT_OBSERVED",
                "Observed snapshot at " + observationTime + " while incident is " + current.status(),
                observationTime);

        if (current.status() == IncidentStatus.VERIFYING && verificationManager != null) {
            VerificationOutcome outcome = verificationManager.evaluate(updated, snapshot, dependencyGraph);
            if (outcome.status() == VerificationStatus.PASSED) {
                updated = updated.appendEvent("VERIFICATION_PASSED", outcome.detail(), observationTime);
                updated = updated.withStatus(IncidentStatus.RESOLVED, observationTime);
                cleanupTracking(updated.id());
            } else if (outcome.status() == VerificationStatus.FAILED) {
                updated = updated.appendEvent("VERIFICATION_FAILED", outcome.detail(), observationTime);
                updated = updated.appendEvent(
                        "ROLLBACK_SKIPPED",
                        "Executed action reversible=" + outcome.actionReversible()
                                + "; no automatic rollback was performed",
                        observationTime);
                updated = updated.appendEvent(
                        "INCIDENT_ESCALATED",
                        "Escalated to administrator after verification timeout",
                        observationTime);
                updated = updated.withStatus(IncidentStatus.ESCALATED, null);
                consecutiveClearSnapshots.put(updated.id(), 0);
            }
        }
        return incidentStore.save(updated);
    }

    private Incident handleEscalatedSnapshot(
            Incident escalated,
            TelemetrySnapshot snapshot,
            List<Symptom> symptoms,
            Instant observationTime) {
        if (symptoms.isEmpty()) {
            int clearCount = consecutiveClearSnapshots.merge(escalated.id(), 1, Integer::sum);
            int threshold = policyProperties != null ? policyProperties.getIncident().getClearSnapshots() : 3;
            if (clearCount >= threshold) {
                Incident closed = escalated.appendEvent(
                        "SYMPTOMS_CLEARED",
                        "symptoms cleared after escalation (" + clearCount + " consecutive healthy snapshots)",
                        observationTime);
                closed = closed.withStatus(IncidentStatus.ESCALATED, observationTime);
                cleanupTracking(closed.id());
                return incidentStore.save(closed);
            }
            Incident waiting = escalated.appendEvent(
                    "SNAPSHOT_OBSERVED",
                    "Observed healthy snapshot " + clearCount + "/" + threshold + " for escalated incident",
                    observationTime);
            return incidentStore.save(waiting);
        }

        consecutiveClearSnapshots.put(escalated.id(), 0);
        recordIncidentHealthTargets(escalated.id(), symptoms);

        Diagnosis diagnosis = diagnosisEngine.diagnose(snapshot, dependencyGraph)
                .orElseThrow(() -> new IllegalStateException("Expected diagnosis when symptoms are present"));

        if (Objects.equals(diagnosis.likelyRootCause(), escalated.rootCause())) {
            Incident unchanged = escalated.appendEvent(
                    "SNAPSHOT_OBSERVED",
                    "Observed recurring symptoms for escalated incident; rootCause unchanged ("
                            + escalated.rootCause() + ")",
                    observationTime);
            return incidentStore.save(unchanged);
        }

        Incident changed = escalated.appendEvent(
                "DIAGNOSIS_CHANGED",
                "Diagnosed likely root cause changed from '" + escalated.rootCause()
                        + "' to '" + diagnosis.likelyRootCause() + "'",
                observationTime);
        changed = recordSymptomsAndDiagnosis(changed, symptoms, diagnosis, observationTime);
        if (isPolicyPipelineConfigured()) {
            changed = evaluateAndDecideAction(changed, snapshot, diagnosis, observationTime);
        }
        return incidentStore.save(changed);
    }

    private Incident recordSymptomsAndDiagnosis(
            Incident incident,
            List<Symptom> symptoms,
            Diagnosis diagnosis,
            Instant now) {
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
                || incident.status() == IncidentStatus.ESCALATED
                ? IncidentStatus.DIAGNOSED
                : incident.status();
        return incident.withDiagnosis(diagnosis.likelyRootCause(), diagnosis.confidence(), statusAfterDiagnosis);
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
            return incident.withStatus(IncidentStatus.ESCALATED, null);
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
            return incident.withStatus(IncidentStatus.ESCALATED, null);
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
                        + " riskScore=" + String.format(Locale.ROOT, "%.4f", chosen.riskScore()),
                now);
        return incident.withStatus(IncidentStatus.ACTION_APPROVED, null);
    }

    private void recordIncidentHealthTargets(String incidentId, List<Symptom> symptoms) {
        Set<String> targets = incidentHealthTargets.computeIfAbsent(
                incidentId, ignored -> ConcurrentHashMap.newKeySet());
        for (Symptom symptom : symptoms) {
            if (symptom.healthTarget() != null && !symptom.healthTarget().isBlank()) {
                targets.add(symptom.healthTarget());
            }
        }
    }

    private void cleanupTracking(String incidentId) {
        incidentHealthTargets.remove(incidentId);
        consecutiveClearSnapshots.remove(incidentId);
        if (verificationManager != null) {
            verificationManager.clearSession(incidentId);
        }
    }

    private Instant resolveObservationTime(TelemetrySnapshot snapshot, Instant clockNow) {
        Instant collectedAt = snapshot.collectedAt();
        if (collectedAt != null && collectedAt.isAfter(clockNow)) {
            return collectedAt;
        }
        return clockNow;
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
