package com.racpr.controller.diagnosis;

import com.racpr.common.model.ActiveState;
import com.racpr.common.model.ServiceStatus;
import com.racpr.common.model.TelemetrySnapshot;
import com.racpr.controller.dependency.DependencyGraph;
import com.racpr.controller.dependency.ServiceImportance;
import com.racpr.controller.detection.FailureDetector;
import com.racpr.controller.detection.Symptom;
import com.racpr.controller.detection.SymptomType;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Rule-based diagnosis engine combining {@link FailureDetector} symptoms with a
 * {@link DependencyGraph} to identify a likely root cause and supporting evidence.
 *
 * <p>Rule 5 convention: when no symptoms are present, {@link #diagnose} returns
 * {@link Optional#empty()}. Explanations always express likelihood rather than proof.
 */
@Component
public class DiagnosisEngine {

    private final FailureDetector failureDetector;

    @Autowired
    public DiagnosisEngine(FailureDetector failureDetector) {
        this.failureDetector = Objects.requireNonNull(failureDetector, "failureDetector must not be null");
    }

    public DiagnosisEngine() {
        this(new FailureDetector());
    }

    /**
     * Evaluates a single snapshot against {@code graph}.
     *
     * @return an empty {@link Optional} when no symptoms are detected (Rule 5).
     */
    public Optional<Diagnosis> diagnose(TelemetrySnapshot snapshot, DependencyGraph graph) {
        return diagnose(snapshot, null, graph, DiagnosisContext.empty());
    }

    /**
     * Evaluates {@code current} (with optional {@code previous} for restart deltas) against {@code graph}.
     *
     * @return an empty {@link Optional} when no symptoms are detected (Rule 5).
     */
    public Optional<Diagnosis> diagnose(
            TelemetrySnapshot current,
            TelemetrySnapshot previous,
            DependencyGraph graph) {
        return diagnose(current, previous, graph, DiagnosisContext.empty());
    }

    /**
     * Evaluates a single snapshot against {@code graph} with streak context.
     */
    public Optional<Diagnosis> diagnose(
            TelemetrySnapshot snapshot,
            DependencyGraph graph,
            DiagnosisContext context) {
        return diagnose(snapshot, null, graph, context);
    }

    /**
     * Evaluates {@code current} (with optional {@code previous} and {@link DiagnosisContext}) against {@code graph}.
     *
     * <p>Rule precedence:
     * <ol>
     *   <li>Dependency down ({@link FailureClass#DEPENDENCY_DOWN})</li>
     *   <li>Service FAILED/INACTIVE with healthy upstream ({@link FailureClass#CRASH})</li>
     *   <li>Disk pressure ({@link FailureClass#DISK_PRESSURE})</li>
     *   <li>Persistent unhealthy health target on active service ({@link FailureClass#HANG})</li>
     *   <li>Transient unhealthy target before threshold / missing dependency / restarts ({@link FailureClass#UNKNOWN})</li>
     * </ol>
     *
     * @return an empty {@link Optional} when no symptoms are detected.
     */
    public Optional<Diagnosis> diagnose(
            TelemetrySnapshot current,
            TelemetrySnapshot previous,
            DependencyGraph graph,
            DiagnosisContext context) {
        Objects.requireNonNull(current, "current snapshot must not be null");
        Objects.requireNonNull(graph, "graph must not be null");
        DiagnosisContext effectiveContext = context != null ? context : DiagnosisContext.empty();

        List<Symptom> symptoms = failureDetector.detect(current, previous, graph);
        // No symptoms -> no diagnosis.
        if (symptoms.isEmpty()) {
            return Optional.empty();
        }

        Map<String, ServiceStatus> serviceStates = indexServiceStates(current);
        List<Symptom> unhealthyChecks = symptoms.stream()
                .filter(s -> s.type() == SymptomType.HEALTH_CHECK_UNHEALTHY)
                .toList();

        Diagnosis missingDependencyFallback = null;
        ActiveUnhealthyCheck activeUnhealthyCandidate = null;
        Diagnosis unmappedAppFaultFallback = null;

        // Evaluate unhealthy health checks first for Rule 1 (DEPENDENCY_DOWN), keeping fallbacks for Rules 4/5.
        for (Symptom checkSymptom : unhealthyChecks) {
            String affectedService = checkSymptom.serviceName();
            if (affectedService == null || !graph.contains(affectedService)) {
                if (unmappedAppFaultFallback == null) {
                    unmappedAppFaultFallback = buildUnmappedHealthCheckDiagnosis(checkSymptom, symptoms);
                }
                continue;
            }

            ServiceStatus affectedStatus = serviceStates.get(affectedService);
            if (isMissingOrUnknown(affectedStatus)) {
                if (missingDependencyFallback == null) {
                    missingDependencyFallback = buildMissingAffectedServiceDiagnosis(
                            checkSymptom, affectedService, symptoms);
                }
                continue;
            }

            if (affectedStatus.activeState() != ActiveState.ACTIVE) {
                // Service itself is not ACTIVE; Rule 2 (CRASH) or missing-upstream fallback handles it.
                continue;
            }

            Map<String, Integer> upstreamDepths = computeUpstreamDepths(affectedService, graph);
            List<String> nonActiveUpstreams = new ArrayList<>();
            List<String> missingUpstreams = new ArrayList<>();

            for (String upstream : upstreamDepths.keySet()) {
                ServiceStatus upstreamStatus = serviceStates.get(upstream);
                if (isMissingOrUnknown(upstreamStatus)) {
                    missingUpstreams.add(upstream);
                } else if (upstreamStatus.activeState() != ActiveState.ACTIVE) {
                    nonActiveUpstreams.add(upstream);
                }
            }

            // Rule 1: Health target unhealthy, service ACTIVE, transitive upstream not ACTIVE -> deepest wins.
            if (!nonActiveUpstreams.isEmpty()) {
                String deepest = selectDeepestUpstream(nonActiveUpstreams, upstreamDepths, graph);
                return Optional.of(buildRule1Diagnosis(
                        checkSymptom,
                        affectedService,
                        deepest,
                        nonActiveUpstreams,
                        missingUpstreams,
                        serviceStates,
                        symptoms));
            }

            // Needed upstream service missing from snapshot (state unknown).
            if (!missingUpstreams.isEmpty()) {
                if (missingDependencyFallback == null) {
                    missingDependencyFallback = buildMissingUpstreamForHealthCheckDiagnosis(
                            checkSymptom, affectedService, missingUpstreams, symptoms);
                }
                continue;
            }

            // Service ACTIVE, all upstreams ACTIVE, health unhealthy -> eligible for Rule 4 (HANG) or Rule 5 (observing).
            if (activeUnhealthyCandidate == null
                    || effectiveContext.streakFor(checkSymptom.healthTarget())
                            > effectiveContext.streakFor(activeUnhealthyCandidate.checkSymptom().healthTarget())) {
                activeUnhealthyCandidate = new ActiveUnhealthyCheck(
                        checkSymptom, affectedService, List.copyOf(upstreamDepths.keySet()));
            }
        }

        // Rule 2: Service itself FAILED or INACTIVE with all upstream dependencies ACTIVE.
        List<ServiceStatus> failingServices = findKnownFailingServices(current, graph);
        Diagnosis failingWithMissingUpstream = null;

        for (ServiceStatus failing : failingServices) {
            String serviceName = failing.serviceName();
            List<String> missingUpstreams = new ArrayList<>();
            boolean hasConfirmedNonActiveUpstream = false;

            for (String upstream : graph.transitiveUpstream(serviceName)) {
                ServiceStatus upstreamStatus = serviceStates.get(upstream);
                if (isMissingOrUnknown(upstreamStatus)) {
                    missingUpstreams.add(upstream);
                } else if (upstreamStatus.activeState() != ActiveState.ACTIVE) {
                    hasConfirmedNonActiveUpstream = true;
                }
            }

            if (hasConfirmedNonActiveUpstream) {
                continue;
            }

            if (missingUpstreams.isEmpty()) {
                return Optional.of(buildRule2Diagnosis(
                        failing, unhealthyChecks, graph, symptoms));
            }

            if (failingWithMissingUpstream == null) {
                failingWithMissingUpstream = buildMissingUpstreamForFailingServiceDiagnosis(
                        failing, missingUpstreams, symptoms);
            }
        }

        // Rule 3: Disk pressure on a service (HIGH if its health target is also unhealthy, else MEDIUM).
        List<Symptom> diskSymptoms = symptoms.stream()
                .filter(s -> s.type() == SymptomType.DISK_PRESSURE)
                .toList();
        if (!diskSymptoms.isEmpty()) {
            return Optional.of(buildDiskPressureDiagnosis(
                    diskSymptoms, unhealthyChecks, graph, symptoms));
        }

        if (missingDependencyFallback != null) {
            return Optional.of(missingDependencyFallback);
        }
        if (failingWithMissingUpstream != null) {
            return Optional.of(failingWithMissingUpstream);
        }

        // Rule 4 (HANG) or Rule 5 (transient app fault, observing).
        if (activeUnhealthyCandidate != null) {
            int streak = effectiveContext.streakFor(activeUnhealthyCandidate.checkSymptom().healthTarget());
            int threshold = effectiveContext.hangThreshold();
            if (streak >= threshold) {
                return Optional.of(buildHangDiagnosis(
                        activeUnhealthyCandidate, streak, threshold, symptoms));
            }
            return Optional.of(buildTransientAppFaultDiagnosis(
                    activeUnhealthyCandidate, streak, threshold, symptoms));
        }

        if (unmappedAppFaultFallback != null) {
            return Optional.of(unmappedAppFaultFallback);
        }

        // Fallback when only restart-count increases were observed.
        return Optional.of(buildRestartOnlyDiagnosis(symptoms, graph));
    }

    private Diagnosis buildRule1Diagnosis(
            Symptom checkSymptom,
            String affectedService,
            String deepestFailing,
            List<String> nonActiveUpstreams,
            List<String> missingUpstreams,
            Map<String, ServiceStatus> serviceStates,
            List<Symptom> symptoms) {
        List<EvidenceItem> evidence = new ArrayList<>();
        evidence.add(new EvidenceItem(
                checkSymptom.detail() + " while service '" + affectedService + "' is ACTIVE",
                "healthCheck:" + checkSymptom.healthTarget()));

        ActiveState deepestState = serviceStates.get(deepestFailing).activeState();
        evidence.add(new EvidenceItem(
                "Upstream dependency '" + deepestFailing + "' of '" + affectedService
                        + "' is in state " + deepestState,
                "service:" + deepestFailing));

        for (String other : nonActiveUpstreams) {
            if (!other.equals(deepestFailing)) {
                evidence.add(new EvidenceItem(
                        "Intermediate upstream dependency '" + other + "' is also non-ACTIVE ("
                                + serviceStates.get(other).activeState() + ")",
                        "service:" + other));
            }
        }

        Confidence confidence = Confidence.HIGH;
        if (!missingUpstreams.isEmpty()) {
            confidence = confidence.reduceOneLevel();
            evidence.add(new EvidenceItem(
                    "Needed upstream service(s) " + String.join(", ", missingUpstreams)
                            + " missing from telemetry snapshot (state unknown); confidence reduced",
                    "snapshot:missing-service"));
        }

        String explanation = "Upstream dependency '" + deepestFailing + "' (state " + deepestState
                + ") is the likely root cause of unhealthy health target '"
                + checkSymptom.healthTarget() + "' on active service '" + affectedService + "'.";

        return new Diagnosis(
                deepestFailing,
                confidence,
                symptoms,
                evidence,
                explanation,
                FailureClass.DEPENDENCY_DOWN);
    }

    private Diagnosis buildRule2Diagnosis(
            ServiceStatus failing,
            List<Symptom> unhealthyChecks,
            DependencyGraph graph,
            List<Symptom> symptoms) {
        String serviceName = failing.serviceName();
        List<EvidenceItem> evidence = new ArrayList<>();
        evidence.add(new EvidenceItem(
                "Service '" + serviceName + "' is in state " + failing.activeState()
                        + " (subState=" + failing.subState() + ")",
                "service:" + serviceName));

        if (graph.transitiveUpstream(serviceName).isEmpty()) {
            evidence.add(new EvidenceItem(
                    "Service '" + serviceName + "' has no upstream dependencies",
                    "dependencyGraph:" + serviceName));
        } else {
            evidence.add(new EvidenceItem(
                    "All upstream dependencies of '" + serviceName + "' ("
                            + String.join(", ", graph.transitiveUpstream(serviceName)) + ") are ACTIVE",
                    "dependencyGraph:" + serviceName));
        }

        for (Symptom check : unhealthyChecks) {
            if (serviceName.equals(check.serviceName())) {
                evidence.add(new EvidenceItem(
                        check.detail(),
                        "healthCheck:" + check.healthTarget()));
            }
        }

        String explanation = "Service '" + serviceName + "' is in state " + failing.activeState()
                + " while all upstream dependencies are ACTIVE, making '" + serviceName
                + "' the likely root cause.";

        return new Diagnosis(
                serviceName,
                Confidence.HIGH,
                symptoms,
                evidence,
                explanation,
                FailureClass.CRASH);
    }

    private Diagnosis buildDiskPressureDiagnosis(
            List<Symptom> diskSymptoms,
            List<Symptom> unhealthyChecks,
            DependencyGraph graph,
            List<Symptom> symptoms) {
        Set<String> unhealthyServices = new LinkedHashSet<>();
        for (Symptom check : unhealthyChecks) {
            if (check.serviceName() != null) {
                unhealthyServices.add(check.serviceName());
            }
        }

        Symptom primary = diskSymptoms.stream()
                .max(Comparator
                        .comparingInt((Symptom s) -> unhealthyServices.contains(s.serviceName()) ? 1 : 0)
                        .thenComparingInt(s -> importanceRank(graph, s.serviceName())))
                .orElse(diskSymptoms.getFirst());

        String serviceName = primary.serviceName();
        List<EvidenceItem> evidence = new ArrayList<>();
        evidence.add(new EvidenceItem(primary.detail(), "disk:" + serviceName));

        boolean targetUnhealthy = false;
        for (Symptom check : unhealthyChecks) {
            if (serviceName != null && serviceName.equals(check.serviceName())) {
                targetUnhealthy = true;
                evidence.add(new EvidenceItem(check.detail(), "healthCheck:" + check.healthTarget()));
            }
        }

        Confidence confidence = targetUnhealthy ? Confidence.HIGH : Confidence.MEDIUM;
        String explanation = targetUnhealthy
                ? "Disk pressure on '" + serviceName + "' is likely impacting its unhealthy health target."
                : "Disk pressure on '" + serviceName + "' is likely degrading service capacity.";

        return new Diagnosis(
                serviceName,
                confidence,
                symptoms,
                evidence,
                explanation,
                FailureClass.DISK_PRESSURE);
    }

    private Diagnosis buildHangDiagnosis(
            ActiveUnhealthyCheck candidate,
            int streak,
            int threshold,
            List<Symptom> symptoms) {
        String affectedService = candidate.affectedService();
        Symptom checkSymptom = candidate.checkSymptom();
        List<String> upstreams = candidate.upstreams();

        List<EvidenceItem> evidence = new ArrayList<>();
        evidence.add(new EvidenceItem(checkSymptom.detail(), "healthCheck:" + checkSymptom.healthTarget()));
        String upstreamNote = upstreams.isEmpty()
                ? "no upstream dependencies configured"
                : "all upstream dependencies (" + String.join(", ", upstreams) + ") are ACTIVE";
        evidence.add(new EvidenceItem(
                "Service '" + affectedService + "' is ACTIVE and " + upstreamNote,
                "service:" + affectedService));
        evidence.add(new EvidenceItem(
                "Health target '" + checkSymptom.healthTarget() + "' remained unhealthy for "
                        + streak + " consecutive snapshots (threshold=" + threshold + ")",
                "healthStreak:" + checkSymptom.healthTarget()));

        String explanation = "Service '" + affectedService + "' is likely experiencing a service hang: health target '"
                + checkSymptom.healthTarget() + "' remained unhealthy for " + streak
                + " consecutive snapshots while '" + affectedService + "' and all upstream dependencies are ACTIVE.";

        return new Diagnosis(
                affectedService,
                Confidence.MEDIUM,
                symptoms,
                evidence,
                explanation,
                FailureClass.HANG);
    }

    private Diagnosis buildTransientAppFaultDiagnosis(
            ActiveUnhealthyCheck candidate,
            int streak,
            int threshold,
            List<Symptom> symptoms) {
        String affectedService = candidate.affectedService();
        Symptom checkSymptom = candidate.checkSymptom();
        List<String> upstreams = candidate.upstreams();

        List<EvidenceItem> evidence = new ArrayList<>();
        evidence.add(new EvidenceItem(
                checkSymptom.detail(),
                "healthCheck:" + checkSymptom.healthTarget()));

        String upstreamNote = upstreams.isEmpty()
                ? "no upstream dependencies configured"
                : "all upstream dependencies (" + String.join(", ", upstreams) + ") are ACTIVE";
        evidence.add(new EvidenceItem(
                "Service '" + affectedService + "' is ACTIVE and " + upstreamNote
                        + "; this looks like an application-level fault, observing ("
                        + streak + "/" + threshold + " before hang threshold)",
                "diagnosis:application-level"));

        String explanation = "An application-level fault on '" + affectedService
                + "' is likely because health target '" + checkSymptom.healthTarget()
                + "' is unhealthy while '" + affectedService + "' and all upstream dependencies are ACTIVE.";

        return new Diagnosis(null, Confidence.LOW, symptoms, evidence, explanation, FailureClass.UNKNOWN);
    }

    private Diagnosis buildMissingAffectedServiceDiagnosis(
            Symptom checkSymptom,
            String affectedService,
            List<Symptom> symptoms) {
        List<EvidenceItem> evidence = List.of(
                new EvidenceItem(checkSymptom.detail(), "healthCheck:" + checkSymptom.healthTarget()),
                new EvidenceItem(
                        "Needed service '" + affectedService
                                + "' is missing from the telemetry snapshot (state unknown); confidence reduced",
                        "snapshot:missing-service"));

        String explanation = "Root cause is likely related to unmonitored service '" + affectedService
                + "' or an application fault, as health target '" + checkSymptom.healthTarget()
                + "' is unhealthy and '" + affectedService + "' is missing from the snapshot.";

        return new Diagnosis(null, Confidence.HIGH.reduceOneLevel(), symptoms, evidence, explanation);
    }

    private Diagnosis buildMissingUpstreamForHealthCheckDiagnosis(
            Symptom checkSymptom,
            String affectedService,
            List<String> missingUpstreams,
            List<Symptom> symptoms) {
        List<EvidenceItem> evidence = List.of(
                new EvidenceItem(
                        checkSymptom.detail() + " while service '" + affectedService + "' is ACTIVE",
                        "healthCheck:" + checkSymptom.healthTarget()),
                new EvidenceItem(
                        "Needed upstream dependency " + String.join(", ", missingUpstreams)
                                + " is missing from the telemetry snapshot (state unknown); confidence reduced",
                        "snapshot:missing-service"));

        String explanation = "An unobserved fault in missing upstream dependency "
                + String.join(", ", missingUpstreams) + " is likely, because health target '"
                + checkSymptom.healthTarget() + "' is unhealthy while '" + affectedService
                + "' is ACTIVE and dependency state is unknown.";

        return new Diagnosis(null, Confidence.HIGH.reduceOneLevel(), symptoms, evidence, explanation);
    }

    private Diagnosis buildMissingUpstreamForFailingServiceDiagnosis(
            ServiceStatus failing,
            List<String> missingUpstreams,
            List<Symptom> symptoms) {
        List<EvidenceItem> evidence = List.of(
                new EvidenceItem(
                        "Service '" + failing.serviceName() + "' is in state " + failing.activeState(),
                        "service:" + failing.serviceName()),
                new EvidenceItem(
                        "Needed upstream dependency " + String.join(", ", missingUpstreams)
                                + " is missing from the telemetry snapshot (state unknown); confidence reduced",
                        "snapshot:missing-service"));

        String explanation = "Service '" + failing.serviceName() + "' is in state " + failing.activeState()
                + ", but root cause is uncertain because needed upstream dependency "
                + String.join(", ", missingUpstreams)
                + " is missing from the snapshot and is likely relevant.";

        return new Diagnosis(null, Confidence.HIGH.reduceOneLevel(), symptoms, evidence, explanation);
    }

    private Diagnosis buildUnmappedHealthCheckDiagnosis(
            Symptom checkSymptom,
            List<Symptom> symptoms) {
        List<EvidenceItem> evidence = List.of(
                new EvidenceItem(
                        checkSymptom.detail() + " (no service mapped in dependency graph; looks like an application-level fault)",
                        "healthCheck:" + checkSymptom.healthTarget()));

        String explanation = "An application-level fault on health target '"
                + checkSymptom.healthTarget() + "' is likely, with no mapped service in the dependency graph.";

        return new Diagnosis(null, Confidence.LOW, symptoms, evidence, explanation);
    }

    private Diagnosis buildRestartOnlyDiagnosis(List<Symptom> symptoms, DependencyGraph graph) {
        Symptom primary = symptoms.stream()
                .max(Comparator.comparingInt(s -> importanceRank(graph, s.serviceName())))
                .orElse(symptoms.getFirst());

        List<EvidenceItem> evidence = symptoms.stream()
                .map(s -> new EvidenceItem(s.detail(), "service:" + s.serviceName()))
                .toList();

        String explanation = "Service '" + primary.serviceName()
                + "' likely experienced transient restarts as its restart count increased.";

        return new Diagnosis(primary.serviceName(), Confidence.LOW, symptoms, evidence, explanation);
    }

    private Map<String, ServiceStatus> indexServiceStates(TelemetrySnapshot snapshot) {
        Map<String, ServiceStatus> map = new LinkedHashMap<>();
        for (ServiceStatus status : snapshot.services()) {
            if (status != null && status.serviceName() != null) {
                map.put(status.serviceName(), status);
            }
        }
        return map;
    }

    private List<ServiceStatus> findKnownFailingServices(
            TelemetrySnapshot snapshot,
            DependencyGraph graph) {
        List<ServiceStatus> failing = new ArrayList<>();
        for (ServiceStatus status : snapshot.services()) {
            if (status != null
                    && graph.contains(status.serviceName())
                    && (status.activeState() == ActiveState.FAILED
                            || status.activeState() == ActiveState.INACTIVE)) {
                failing.add(status);
            }
        }
        failing.sort(Comparator.comparingInt(
                (ServiceStatus s) -> importanceRank(graph, s.serviceName())).reversed());
        return failing;
    }

    private boolean isMissingOrUnknown(ServiceStatus status) {
        return status == null || status.activeState() == null || status.activeState() == ActiveState.UNKNOWN;
    }

    /**
     * Computes longest-path depth from {@code rootService} to each transitive upstream dependency.
     * In a DAG, deeper dependencies sit further down the dependency stack.
     */
    private Map<String, Integer> computeUpstreamDepths(String rootService, DependencyGraph graph) {
        Map<String, Integer> depths = new LinkedHashMap<>();
        depths.put(rootService, 0);
        Deque<String> queue = new ArrayDeque<>();
        queue.add(rootService);

        while (!queue.isEmpty()) {
            String current = queue.poll();
            int nextDepth = depths.get(current) + 1;
            for (String upstream : graph.directUpstream(current)) {
                if (nextDepth > depths.getOrDefault(upstream, 0)) {
                    depths.put(upstream, nextDepth);
                    queue.add(upstream);
                }
            }
        }
        depths.remove(rootService);
        return depths;
    }

    private String selectDeepestUpstream(
            List<String> candidates,
            Map<String, Integer> upstreamDepths,
            DependencyGraph graph) {
        return candidates.stream()
                .max(Comparator
                        .comparingInt((String svc) -> upstreamDepths.getOrDefault(svc, 0))
                        .thenComparingInt(svc -> importanceRank(graph, svc)))
                .orElse(candidates.getFirst());
    }

    private int importanceRank(DependencyGraph graph, String serviceName) {
        return graph.importanceOf(serviceName)
                .map(ServiceImportance::ordinal)
                .orElse(-1);
    }

    private record ActiveUnhealthyCheck(
            Symptom checkSymptom,
            String affectedService,
            List<String> upstreams) {}
}
