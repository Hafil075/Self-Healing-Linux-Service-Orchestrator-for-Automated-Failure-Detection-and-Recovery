package com.racpr.controller.incident;

import com.racpr.common.model.ActionCommand;
import com.racpr.common.model.ActionResult;
import com.racpr.common.model.TelemetrySnapshot;
import com.racpr.controller.audit.AuditEntry;
import com.racpr.controller.audit.AuditLog;
import com.racpr.controller.config.PolicyProperties;
import com.racpr.controller.dependency.DependencyGraph;
import com.racpr.controller.detection.FailureDetector;
import com.racpr.controller.detection.Symptom;
import com.racpr.controller.diagnosis.Confidence;
import com.racpr.controller.diagnosis.Diagnosis;
import com.racpr.controller.diagnosis.DiagnosisContext;
import com.racpr.controller.diagnosis.DiagnosisEngine;
import com.racpr.controller.diagnosis.EvidenceItem;
import com.racpr.controller.diagnosis.FailureClass;
import com.racpr.controller.diagnosis.HealthStreakTracker;
import com.racpr.controller.telemetry.TelemetryStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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
import java.util.ArrayList;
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

    private static final Logger log = LoggerFactory.getLogger(IncidentService.class);
    private static final int MAX_APPROVAL_COMMENT_LENGTH = 500;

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
    private final HealthStreakTracker healthStreakTracker;
    private final TelemetryStore telemetryStore;
    private final AuditLog auditLog;

    private final ConcurrentHashMap<String, Set<String>> incidentHealthTargets = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, FailureClass> incidentFailureClasses = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Integer> consecutiveClearSnapshots = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, TelemetrySnapshot> latestSnapshotsByHost = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Diagnosis> lastDiagnosisByIncident = new ConcurrentHashMap<>();

    public IncidentService(
            IncidentStore incidentStore,
            FailureDetector failureDetector,
            DiagnosisEngine diagnosisEngine,
            DependencyGraph dependencyGraph,
            Clock clock) {
        this(incidentStore, failureDetector, diagnosisEngine, dependencyGraph, clock,
                null, null, null, null, null, null, null, new HealthStreakTracker(), null, null);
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
                candidateGenerator, policyGuard, riskEvaluator, actionQueue, actionHistory,
                policyProperties, null, new HealthStreakTracker(), null, null);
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
            PolicyProperties policyProperties,
            VerificationManager verificationManager) {
        this(incidentStore, failureDetector, diagnosisEngine, dependencyGraph, clock,
                candidateGenerator, policyGuard, riskEvaluator, actionQueue, actionHistory,
                policyProperties, verificationManager, new HealthStreakTracker(), null, null);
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
            PolicyProperties policyProperties,
            VerificationManager verificationManager,
            HealthStreakTracker healthStreakTracker) {
        this(incidentStore, failureDetector, diagnosisEngine, dependencyGraph, clock,
                candidateGenerator, policyGuard, riskEvaluator, actionQueue, actionHistory,
                policyProperties, verificationManager, healthStreakTracker, null, null);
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
            VerificationManager verificationManager,
            HealthStreakTracker healthStreakTracker,
            TelemetryStore telemetryStore,
            AuditLog auditLog) {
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
        this.healthStreakTracker = healthStreakTracker != null ? healthStreakTracker : new HealthStreakTracker();
        this.telemetryStore = telemetryStore;
        this.auditLog = auditLog;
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

        incident = appendAndAudit(
                incident,
                "ACTION_RESULT",
                "actionId=" + result.actionId()
                        + " success=" + result.success()
                        + " durationMs=" + result.durationMs()
                        + " summary=" + result.summary(),
                now);

        if (result.success()) {
            incident = incident.withStatus(IncidentStatus.ACTION_EXECUTED, null);
            incident = appendAndAudit(
                    incident,
                    "ACTION_EXECUTED",
                    "Executed " + completedAction.command().type() + "("
                            + completedAction.command().targetService() + ")",
                    now);
            incident = incident.withStatus(IncidentStatus.VERIFYING, null);

            long windowSeconds = policyProperties != null ? policyProperties.getVerification().getWindowSeconds() : 30;
            long timeoutSeconds = policyProperties != null ? policyProperties.getVerification().getTimeoutSeconds() : 60;
            incident = appendAndAudit(
                    incident,
                    "VERIFICATION_STARTED",
                    "Started verification (windowSeconds=" + windowSeconds + ", timeoutSeconds=" + timeoutSeconds + ")",
                    now);

            if (verificationManager != null) {
                Set<String> targets = incidentHealthTargets.getOrDefault(incident.id(), Set.of());
                FailureClass failureClass = incidentFailureClasses.getOrDefault(incident.id(), FailureClass.UNKNOWN);
                verificationManager.startVerification(
                        incident.id(),
                        completedAction.command(),
                        targets,
                        result.finishedAt(),
                        failureClass);
            }
        } else {
            incident = appendAndAudit(
                    incident,
                    "ACTION_FAILED",
                    "Action " + completedAction.command().type() + "("
                            + completedAction.command().targetService() + ") failed: " + result.summary(),
                    now);
            incident = appendAndAudit(
                    incident,
                    "INCIDENT_ESCALATED",
                    "Escalated to administrator after action execution failed (no automatic retry)",
                    now);
            incident = incident.withStatus(IncidentStatus.ESCALATED, null);
            consecutiveClearSnapshots.put(incident.id(), 0);
        }

        return Optional.of(incidentStore.save(incident));
    }

    /**
     * Approves a {@code PENDING_APPROVAL} incident, re-evaluating all non-permission gates against the latest snapshot.
     */
    public synchronized ApprovalOutcome approve(String incidentId, String comment) {
        validateComment(comment);
        Optional<Incident> found = incidentStore.findById(incidentId);
        if (found.isEmpty()) {
            return ApprovalOutcome.notFound(incidentId);
        }
        Incident incident = found.get();
        if (incident.status() != IncidentStatus.PENDING_APPROVAL || incident.pendingAction() == null) {
            return ApprovalOutcome.conflict("Incident '" + incidentId + "' is in state "
                    + incident.status() + ", not PENDING_APPROVAL");
        }
        if (!isPolicyPipelineConfigured()) {
            return ApprovalOutcome.conflict("Policy pipeline is not configured");
        }

        Instant now = clock.instant();
        PendingAction pending = incident.pendingAction();
        TelemetrySnapshot latestSnapshot = resolveLatestSnapshot(incident.hostId(), now);
        Diagnosis diagnosis = lastDiagnosisByIncident.getOrDefault(incident.id(), fallbackDiagnosis(incident));
        ActionCandidate candidate = new ActionCandidate(
                incident.hostId(), pending.type(), pending.targetService(), pending.rationale());
        IncidentContext context = new IncidentContext(incident, latestSnapshot, diagnosis, dependencyGraph);

        PolicyDecision recheck = policyGuard.evaluateWithoutPermissionGate(candidate, context);
        for (GateEvaluation eval : recheck.gateEvaluations()) {
            incident = appendAndAudit(
                    incident,
                    "GATE_EVALUATED",
                    candidate.type() + "(" + candidate.targetService() + ") [approval-recheck] -> "
                            + eval.gateName() + " passed=" + eval.result().passed()
                            + " reason=" + eval.result().reason(),
                    now);
        }

        if (!recheck.approved()) {
            List<String> failedGates = new ArrayList<>();
            List<String> failedReasons = new ArrayList<>();
            for (GateEvaluation eval : recheck.gateEvaluations()) {
                if (!eval.result().passed()) {
                    failedGates.add(eval.gateName());
                    failedReasons.add(eval.gateName() + ": " + eval.result().reason());
                }
            }
            String failureSummary = "Escalated because safety gate re-evaluation failed on approval ("
                    + String.join(", ", failedGates) + "): " + String.join("; ", failedReasons);
            incident = appendAndAudit(incident, "INCIDENT_ESCALATED", failureSummary, now);
            incident = incident.withStatus(IncidentStatus.ESCALATED, null);
            consecutiveClearSnapshots.put(incident.id(), 0);
            Incident saved = incidentStore.save(incident);
            return ApprovalOutcome.gateFailed(saved, failedGates, failureSummary);
        }

        String commentSuffix = (comment != null && !comment.isBlank()) ? " (comment=" + comment + ")" : "";
        incident = appendAndAudit(
                incident,
                "APPROVAL_GRANTED",
                "Administrator approved " + pending.type() + "(" + pending.targetService() + ")" + commentSuffix,
                now);

        ActionCommand command = new ActionCommand(
                UUID.randomUUID().toString(),
                incident.hostId(),
                pending.type(),
                pending.targetService(),
                Duration.ofSeconds(policyProperties.getActionTimeoutSeconds()));

        actionQueue.enqueue(command, incident.id());
        actionHistory.record(incident.hostId(), pending.targetService(), pending.type(), now);

        incident = appendAndAudit(
                incident,
                "ACTION_APPROVED",
                "Enqueued approved actionId=" + command.actionId() + " type=" + command.type()
                        + " target=" + command.targetService()
                        + " riskScore=" + String.format(Locale.ROOT, "%.4f", pending.riskScore()),
                now);
        incident = incident.withStatus(IncidentStatus.ACTION_APPROVED, null);
        return ApprovalOutcome.approved(incidentStore.save(incident));
    }

    /**
     * Rejects a {@code PENDING_APPROVAL} incident and transitions it to {@code ESCALATED}.
     */
    public synchronized ApprovalOutcome reject(String incidentId, String comment) {
        validateComment(comment);
        Optional<Incident> found = incidentStore.findById(incidentId);
        if (found.isEmpty()) {
            return ApprovalOutcome.notFound(incidentId);
        }
        Incident incident = found.get();
        if (incident.status() != IncidentStatus.PENDING_APPROVAL || incident.pendingAction() == null) {
            return ApprovalOutcome.conflict("Incident '" + incidentId + "' is in state "
                    + incident.status() + ", not PENDING_APPROVAL");
        }

        Instant now = clock.instant();
        PendingAction pending = incident.pendingAction();
        String commentSuffix = (comment != null && !comment.isBlank()) ? " (comment=" + comment + ")" : "";
        incident = appendAndAudit(
                incident,
                "APPROVAL_REJECTED",
                "Administrator rejected " + pending.type() + "(" + pending.targetService() + ")" + commentSuffix,
                now);
        incident = appendAndAudit(
                incident,
                "INCIDENT_ESCALATED",
                "Escalated after administrator rejected pending action",
                now);
        incident = incident.withStatus(IncidentStatus.ESCALATED, null);
        consecutiveClearSnapshots.put(incident.id(), 0);
        return ApprovalOutcome.rejected(incidentStore.save(incident));
    }

    /**
     * Expires any {@code PENDING_APPROVAL} incidents older than {@code policy.approval.timeoutMinutes}.
     */
    public synchronized int expirePendingApprovals() {
        Instant now = clock.instant();
        int expiredCount = 0;
        for (Incident candidate : incidentStore.findAll()) {
            if (candidate.status() == IncidentStatus.PENDING_APPROVAL
                    && isApprovalExpired(candidate, now)) {
                Incident expired = expirePendingApproval(candidate, now);
                incidentStore.save(expired);
                expiredCount++;
            }
        }
        return expiredCount;
    }

    /**
     * Evaluates a telemetry snapshot, enforcing in-flight guards, verification windows, and escalation lifecycle.
     */
    public synchronized Optional<Incident> process(TelemetrySnapshot snapshot) {
        Objects.requireNonNull(snapshot, "snapshot must not be null");
        Instant now = clock.instant();
        Instant observationTime = resolveObservationTime(snapshot, now);
        latestSnapshotsByHost.put(snapshot.hostId(), snapshot);
        healthStreakTracker.recordSnapshot(snapshot);

        Optional<Incident> existingOpen = incidentStore.findOpenByHost(snapshot.hostId());

        // In-flight & pending-approval guards.
        if (existingOpen.isPresent()) {
            Incident current = existingOpen.get();
            if (current.status() == IncidentStatus.ACTION_EXECUTED
                    || current.status() == IncidentStatus.VERIFYING) {
                return Optional.of(handlePostExecutionSnapshot(current, snapshot, observationTime));
            }
            if (current.status() == IncidentStatus.PENDING_APPROVAL) {
                if (isApprovalExpired(current, observationTime)) {
                    return Optional.of(incidentStore.save(expirePendingApproval(current, observationTime)));
                }
                Incident updated = appendAndAudit(
                        current,
                        "SNAPSHOT_OBSERVED",
                        "Observed snapshot at " + observationTime + " while awaiting administrator approval",
                        observationTime);
                return Optional.of(incidentStore.save(updated));
            }
            if (actionQueue != null && actionQueue.hasPendingForIncident(current.id())) {
                Incident updated = appendAndAudit(
                        current,
                        "SNAPSHOT_OBSERVED",
                        "Observed snapshot at " + observationTime + " while action is in-flight",
                        observationTime);
                return Optional.of(incidentStore.save(updated));
            }
        }

        List<Symptom> symptoms = failureDetector.detect(snapshot, dependencyGraph);

        // Escalated incident lifecycle.
        if (existingOpen.isPresent() && existingOpen.get().status() == IncidentStatus.ESCALATED) {
            return Optional.of(handleEscalatedSnapshot(existingOpen.get(), snapshot, symptoms, observationTime));
        }

        if (symptoms.isEmpty()) {
            if (existingOpen.isPresent()) {
                // Only verification may transition an incident to RESOLVED.
                Incident updated = appendAndAudit(
                        existingOpen.get(),
                        "SYMPTOMS_CLEARED",
                        "Symptoms cleared in latest telemetry snapshot; awaiting verification before resolution",
                        observationTime);
                return Optional.of(incidentStore.save(updated));
            }
            return Optional.empty();
        }

        Diagnosis diagnosis = diagnosisEngine.diagnose(snapshot, dependencyGraph, buildDiagnosisContext(snapshot.hostId()))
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
        Incident updated = appendAndAudit(
                current,
                "SNAPSHOT_OBSERVED",
                "Observed snapshot at " + observationTime + " while incident is " + current.status(),
                observationTime);

        if (current.status() == IncidentStatus.VERIFYING && verificationManager != null) {
            VerificationOutcome outcome = verificationManager.evaluate(updated, snapshot, dependencyGraph);
            if (outcome.status() == VerificationStatus.PASSED) {
                updated = appendAndAudit(updated, "VERIFICATION_PASSED", outcome.detail(), observationTime);
                updated = updated.withStatus(IncidentStatus.RESOLVED, observationTime);
                cleanupTracking(updated.id());
            } else if (outcome.status() == VerificationStatus.FAILED) {
                updated = appendAndAudit(updated, "VERIFICATION_FAILED", outcome.detail(), observationTime);
                updated = appendAndAudit(
                        updated,
                        "ROLLBACK_SKIPPED",
                        "Executed action reversible=" + outcome.actionReversible()
                                + "; no automatic rollback was performed",
                        observationTime);
                updated = appendAndAudit(
                        updated,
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
                Incident closed = appendAndAudit(
                        escalated,
                        "SYMPTOMS_CLEARED",
                        "symptoms cleared after escalation (" + clearCount + " consecutive healthy snapshots)",
                        observationTime);
                closed = closed.withStatus(IncidentStatus.ESCALATED, observationTime);
                cleanupTracking(closed.id());
                return incidentStore.save(closed);
            }
            Incident waiting = appendAndAudit(
                    escalated,
                    "SNAPSHOT_OBSERVED",
                    "Observed healthy snapshot " + clearCount + "/" + threshold + " for escalated incident",
                    observationTime);
            return incidentStore.save(waiting);
        }

        consecutiveClearSnapshots.put(escalated.id(), 0);
        recordIncidentHealthTargets(escalated.id(), symptoms);

        Diagnosis diagnosis = diagnosisEngine.diagnose(snapshot, dependencyGraph, buildDiagnosisContext(snapshot.hostId()))
                .orElseThrow(() -> new IllegalStateException("Expected diagnosis when symptoms are present"));

        if (Objects.equals(diagnosis.likelyRootCause(), escalated.rootCause())) {
            Incident unchanged = appendAndAudit(
                    escalated,
                    "SNAPSHOT_OBSERVED",
                    "Observed recurring symptoms for escalated incident; rootCause unchanged ("
                            + escalated.rootCause() + ")",
                    observationTime);
            return incidentStore.save(unchanged);
        }

        Incident changed = appendAndAudit(
                escalated,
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
        incidentFailureClasses.put(incident.id(), diagnosis.failureClass());
        lastDiagnosisByIncident.put(incident.id(), diagnosis);
        incident = appendAndAudit(
                incident,
                "SYMPTOMS_DETECTED",
                formatSymptoms(symptoms),
                now);
        incident = appendAndAudit(
                incident,
                "DIAGNOSIS_RECORDED",
                diagnosis.explanation() + " [failureClass=" + diagnosis.failureClass()
                        + ", confidence=" + diagnosis.confidence()
                        + ", likelyRootCause=" + diagnosis.likelyRootCause() + "]",
                now);
        for (EvidenceItem item : diagnosis.evidence()) {
            incident = appendAndAudit(
                    incident,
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
            return appendAndAudit(
                    incident,
                    "ACTION_DEFERRED",
                    "An approved action is already pending or dispatched for incident '" + incident.id() + "'",
                    now);
        }

        IncidentContext context = new IncidentContext(incident, snapshot, diagnosis, dependencyGraph);
        List<ActionCandidate> candidates = candidateGenerator.generate(diagnosis, context);
        if (candidates.isEmpty()) {
            incident = appendAndAudit(
                    incident,
                    "CANDIDATES_GENERATED",
                    "No recovery candidates generated (rootCause=" + diagnosis.likelyRootCause() + ")",
                    now);
            incident = appendAndAudit(
                    incident,
                    "INCIDENT_ESCALATED",
                    "Escalated to administrator: no safe candidate actions generated",
                    now);
            return incident.withStatus(IncidentStatus.ESCALATED, null);
        }

        String candidateSummary = candidates.stream()
                .map(c -> c.type() + "(" + c.targetService() + ")")
                .collect(Collectors.joining(", "));
        incident = appendAndAudit(
                incident,
                "CANDIDATES_GENERATED",
                "Generated candidates: " + candidateSummary,
                now);

        List<PolicyDecision> decisions = policyGuard.evaluateAll(candidates, context);
        for (PolicyDecision decision : decisions) {
            ActionCandidate candidate = decision.candidate();
            for (GateEvaluation eval : decision.gateEvaluations()) {
                incident = appendAndAudit(
                        incident,
                        "GATE_EVALUATED",
                        candidate.type() + "(" + candidate.targetService() + ") -> "
                                + eval.gateName() + " passed=" + eval.result().passed()
                                + " reason=" + eval.result().reason(),
                        now);
            }
        }

        RecoveryOutcome outcome = riskEvaluator.evaluate(decisions, context);
        if (outcome.escalate() || outcome.chosenAction().isEmpty()) {
            Optional<ScoredAction> bestApprovable = riskEvaluator.selectBestApprovable(decisions, context);
            if (bestApprovable.isPresent()) {
                ScoredAction approvable = bestApprovable.get();
                ActionCandidate candidate = approvable.candidate();
                PendingAction pending = new PendingAction(
                        candidate.type(),
                        candidate.targetService(),
                        candidate.rationale(),
                        approvable.riskScore(),
                        now);
                incident = appendAndAudit(
                        incident,
                        "APPROVAL_REQUESTED",
                        "Requested administrator approval for " + candidate.type() + "(" + candidate.targetService()
                                + "): " + candidate.rationale()
                                + " [riskScore=" + String.format(Locale.ROOT, "%.4f", approvable.riskScore()) + "]",
                        now);
                return incident.withPendingApproval(pending);
            }
            incident = appendAndAudit(
                    incident,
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

        incident = appendAndAudit(
                incident,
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
        incidentFailureClasses.remove(incidentId);
        lastDiagnosisByIncident.remove(incidentId);
        consecutiveClearSnapshots.remove(incidentId);
        if (verificationManager != null) {
            verificationManager.clearSession(incidentId);
        }
    }

    private boolean isApprovalExpired(Incident incident, Instant effectiveTime) {
        PendingAction pending = incident.pendingAction();
        if (pending == null || pending.requestedAt() == null) {
            return false;
        }
        long timeoutMinutes = policyProperties != null ? policyProperties.getApproval().getTimeoutMinutes() : 30L;
        return !effectiveTime.isBefore(pending.requestedAt().plus(Duration.ofMinutes(timeoutMinutes)));
    }

    private Incident expirePendingApproval(Incident incident, Instant effectiveTime) {
        long timeoutMinutes = policyProperties != null ? policyProperties.getApproval().getTimeoutMinutes() : 30L;
        Incident updated = appendAndAudit(
                incident,
                "APPROVAL_EXPIRED",
                "Administrator approval timed out after " + timeoutMinutes + " minute(s)",
                effectiveTime);
        updated = appendAndAudit(
                updated,
                "INCIDENT_ESCALATED",
                "Escalated after administrator approval timeout",
                effectiveTime);
        consecutiveClearSnapshots.put(updated.id(), 0);
        return updated.withStatus(IncidentStatus.ESCALATED, null);
    }

    private TelemetrySnapshot resolveLatestSnapshot(String hostId, Instant fallbackTime) {
        if (telemetryStore != null) {
            Optional<TelemetrySnapshot> stored = telemetryStore.latestForHost(hostId);
            if (stored.isPresent()) {
                return stored.get();
            }
        }
        TelemetrySnapshot cached = latestSnapshotsByHost.get(hostId);
        if (cached != null) {
            return cached;
        }
        return new TelemetrySnapshot(hostId, fallbackTime, List.of(), List.of());
    }

    private Diagnosis fallbackDiagnosis(Incident incident) {
        return new Diagnosis(
                incident.rootCause(),
                incident.confidence() != null ? incident.confidence() : Confidence.LOW,
                List.of(),
                List.of(),
                "Previously recorded diagnosis is likely still applicable",
                incidentFailureClasses.getOrDefault(incident.id(), FailureClass.UNKNOWN));
    }

    private static void validateComment(String comment) {
        if (comment != null && comment.length() > MAX_APPROVAL_COMMENT_LENGTH) {
            throw new IllegalArgumentException(
                    "Approval comment must not exceed " + MAX_APPROVAL_COMMENT_LENGTH + " characters");
        }
    }

    private Incident appendAndAudit(Incident incident, String type, String detail, Instant at) {
        Incident updated = incident.appendEvent(type, detail, at);
        if (auditLog != null) {
            String actor = type.startsWith("APPROVAL_") ? "admin" : "system";
            try {
                auditLog.record(new AuditEntry(at, updated.id(), updated.hostId(), type, detail, actor));
            } catch (Exception e) {
                log.warn("Failed to record audit entry for incident {} event {}: {}", updated.id(), type, e.getMessage());
            }
        }
        return updated;
    }

    private DiagnosisContext buildDiagnosisContext(String hostId) {
        int threshold = policyProperties != null ? policyProperties.getHang().getConsecutiveSnapshots() : 3;
        return new DiagnosisContext(healthStreakTracker.streaksForHost(hostId), threshold);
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
        return appendAndAudit(opened, "INCIDENT_OPENED", "Opened incident for host '" + hostId + "'", openedAt);
    }

    private String formatSymptoms(List<Symptom> symptoms) {
        return symptoms.stream()
                .map(s -> s.type() + ": " + s.detail())
                .collect(Collectors.joining("; "));
    }
}
