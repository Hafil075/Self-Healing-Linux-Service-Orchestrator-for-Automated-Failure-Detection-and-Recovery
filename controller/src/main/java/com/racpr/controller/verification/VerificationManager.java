package com.racpr.controller.verification;

import com.racpr.common.model.ActionCommand;
import com.racpr.common.model.ActionType;
import com.racpr.common.model.ActiveState;
import com.racpr.common.model.DiskUsage;
import com.racpr.common.model.HealthCheckResult;
import com.racpr.common.model.ServiceStatus;
import com.racpr.common.model.TelemetrySnapshot;
import com.racpr.controller.config.PolicyProperties;
import com.racpr.controller.dependency.DependencyGraph;
import com.racpr.controller.dependency.ServiceDefinition;
import com.racpr.controller.diagnosis.FailureClass;
import com.racpr.controller.incident.Incident;
import com.racpr.controller.policy.ReversibilityGate;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Evaluates post-action telemetry against an observation window before declaring recovery {@code RESOLVED}.
 *
 * <p>No automatic rollback is performed on timeout; instead, verification reports whether the
 * executed action was reversible so an administrator can inspect and decide.
 */
@Component
public class VerificationManager {

    private final PolicyProperties policy;
    private final Clock clock;
    private final ConcurrentHashMap<String, VerificationSession> sessions = new ConcurrentHashMap<>();

    public VerificationManager(PolicyProperties policy, Clock clock) {
        this.policy = Objects.requireNonNull(policy, "policy must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    public void startVerification(
            String incidentId,
            ActionCommand executedAction,
            Set<String> relatedHealthTargets,
            Instant actionResultAt) {
        startVerification(incidentId, executedAction, relatedHealthTargets, actionResultAt, FailureClass.UNKNOWN);
    }

    public void startVerification(
            String incidentId,
            ActionCommand executedAction,
            Set<String> relatedHealthTargets,
            Instant actionResultAt,
            FailureClass failureClass) {
        Objects.requireNonNull(incidentId, "incidentId must not be null");
        Objects.requireNonNull(executedAction, "executedAction must not be null");
        Objects.requireNonNull(relatedHealthTargets, "relatedHealthTargets must not be null");
        Instant startedAt = actionResultAt != null ? actionResultAt : clock.instant();
        FailureClass resolvedClass = failureClass != null ? failureClass : FailureClass.UNKNOWN;
        sessions.put(incidentId, new VerificationSession(
                executedAction,
                Set.copyOf(relatedHealthTargets),
                startedAt,
                resolvedClass));
    }

    public VerificationOutcome evaluate(
            Incident incident,
            TelemetrySnapshot snapshot,
            DependencyGraph dependencyGraph) {
        Objects.requireNonNull(incident, "incident must not be null");
        Objects.requireNonNull(snapshot, "snapshot must not be null");
        Objects.requireNonNull(dependencyGraph, "dependencyGraph must not be null");

        VerificationSession session = sessions.get(incident.id());
        if (session == null) {
            return new VerificationOutcome(
                    VerificationStatus.IN_PROGRESS,
                    "No active verification session found for incident '" + incident.id() + "'",
                    null);
        }

        Instant observationTime = resolveObservationTime(snapshot);
        long windowSeconds = policy.getVerification().getWindowSeconds();
        long timeoutSeconds = policy.getVerification().getTimeoutSeconds();

        synchronized (session) {
            Set<String> targets = new LinkedHashSet<>(session.relatedHealthTargets());
            if (incident.rootCause() != null) {
                dependencyGraph.healthTargetOf(incident.rootCause()).ifPresent(targets::add);
            }

            boolean isDiskPressure = session.failureClass() == FailureClass.DISK_PRESSURE
                    || session.executedAction().type() == ActionType.CLEAN_PATH;
            boolean healthy = isRootCauseActive(incident.rootCause(), snapshot)
                    && areAllTargetsHealthy(targets, snapshot)
                    && (!isDiskPressure || isDiskBelowThreshold(incident.rootCause(), snapshot, dependencyGraph));

            if (healthy) {
                if (session.conditionFirstTrueAt == null) {
                    session.conditionFirstTrueAt = observationTime;
                }
                long sustainedSeconds = Duration.between(session.conditionFirstTrueAt, observationTime).getSeconds();
                if (sustainedSeconds >= windowSeconds) {
                    sessions.remove(incident.id());
                    return new VerificationOutcome(
                            VerificationStatus.PASSED,
                            "Root cause '" + incident.rootCause() + "' ACTIVE and health targets "
                                    + (targets.isEmpty() ? "[]" : targets)
                                    + " healthy continuously for " + sustainedSeconds + "s (window=" + windowSeconds + "s)",
                            null);
                }

                long elapsedSinceAction = Duration.between(session.actionResultAt, observationTime).getSeconds();
                if (elapsedSinceAction >= timeoutSeconds) {
                    return failVerification(incident.id(), session, elapsedSinceAction, timeoutSeconds);
                }

                return new VerificationOutcome(
                        VerificationStatus.IN_PROGRESS,
                        "Verification condition satisfied for " + sustainedSeconds + "s of " + windowSeconds + "s window",
                        null);
            }

            // Failing snapshot resets the continuous healthy observation window.
            boolean wasReset = session.conditionFirstTrueAt != null;
            session.conditionFirstTrueAt = null;

            long elapsedSinceAction = Duration.between(session.actionResultAt, observationTime).getSeconds();
            if (elapsedSinceAction >= timeoutSeconds) {
                return failVerification(incident.id(), session, elapsedSinceAction, timeoutSeconds);
            }

            String reason = wasReset
                    ? "Verification condition failed; observation window reset"
                    : "Verification condition not yet satisfied (elapsed=" + elapsedSinceAction
                            + "s of timeout=" + timeoutSeconds + "s)";
            return new VerificationOutcome(VerificationStatus.IN_PROGRESS, reason, null);
        }
    }

    public void clearSession(String incidentId) {
        if (incidentId != null) {
            sessions.remove(incidentId);
        }
    }

    private VerificationOutcome failVerification(
            String incidentId,
            VerificationSession session,
            long elapsedSeconds,
            long timeoutSeconds) {
        sessions.remove(incidentId);
        boolean reversible = ReversibilityGate.isReversible(session.executedAction().type());
        return new VerificationOutcome(
                VerificationStatus.FAILED,
                "Verification timed out after " + elapsedSeconds + "s (timeout=" + timeoutSeconds
                        + "s) without sustained recovery for action "
                        + session.executedAction().type() + "(" + session.executedAction().targetService() + ")",
                reversible);
    }

    private Instant resolveObservationTime(TelemetrySnapshot snapshot) {
        Instant now = clock.instant();
        Instant collectedAt = snapshot.collectedAt();
        if (collectedAt != null && collectedAt.isAfter(now)) {
            return collectedAt;
        }
        return now;
    }

    private boolean isRootCauseActive(String rootCause, TelemetrySnapshot snapshot) {
        if (rootCause == null || rootCause.isBlank()) {
            return false;
        }
        for (ServiceStatus status : snapshot.services()) {
            if (status != null && rootCause.equals(status.serviceName())) {
                return status.activeState() == ActiveState.ACTIVE;
            }
        }
        return false;
    }

    private boolean areAllTargetsHealthy(Set<String> targets, TelemetrySnapshot snapshot) {
        for (String target : targets) {
            HealthCheckResult match = null;
            for (HealthCheckResult check : snapshot.healthChecks()) {
                if (check != null && target.equals(check.targetName())) {
                    match = check;
                    break;
                }
            }
            if (match == null || !match.healthy()) {
                return false;
            }
        }
        return true;
    }

    private boolean isDiskBelowThreshold(
            String rootCause,
            TelemetrySnapshot snapshot,
            DependencyGraph dependencyGraph) {
        if (rootCause == null || snapshot.disks() == null) {
            return false;
        }
        Optional<ServiceDefinition> maybeDef = dependencyGraph.profileOf(rootCause);
        if (maybeDef.isEmpty()
                || maybeDef.get().diskMount() == null
                || maybeDef.get().diskThresholdPercent() == null) {
            return false;
        }
        String diskMount = maybeDef.get().diskMount();
        int threshold = maybeDef.get().diskThresholdPercent();
        for (DiskUsage disk : snapshot.disks()) {
            if (disk != null && diskMount.equals(disk.mountPoint())) {
                return disk.usedPercent() < threshold;
            }
        }
        return false;
    }

    private static final class VerificationSession {
        private final ActionCommand executedAction;
        private final Set<String> relatedHealthTargets;
        private final Instant actionResultAt;
        private final FailureClass failureClass;
        private Instant conditionFirstTrueAt;

        private VerificationSession(
                ActionCommand executedAction,
                Set<String> relatedHealthTargets,
                Instant actionResultAt,
                FailureClass failureClass) {
            this.executedAction = executedAction;
            this.relatedHealthTargets = relatedHealthTargets;
            this.actionResultAt = actionResultAt;
            this.failureClass = failureClass;
        }

        private ActionCommand executedAction() {
            return executedAction;
        }

        private Set<String> relatedHealthTargets() {
            return relatedHealthTargets;
        }

        private FailureClass failureClass() {
            return failureClass;
        }
    }
}
