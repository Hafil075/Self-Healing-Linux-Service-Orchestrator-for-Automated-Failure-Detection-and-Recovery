package com.racpr.controller.detection;

import com.racpr.common.model.ActiveState;
import com.racpr.common.model.HealthCheckResult;
import com.racpr.common.model.ServiceStatus;
import com.racpr.common.model.TelemetrySnapshot;
import com.racpr.controller.dependency.DependencyGraph;
import com.racpr.controller.dependency.HealthTargetDefinition;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Extracts {@link Symptom}s from {@link TelemetrySnapshot}s using a {@link DependencyGraph}.
 *
 * <p>Services not present in the dependency graph are ignored without raising errors.
 */
@Component
public class FailureDetector {

    private final DependencyGraph defaultGraph;

    @Autowired
    public FailureDetector() {
        this(DependencyGraph.empty());
    }

    public FailureDetector(DependencyGraph defaultGraph) {
        this.defaultGraph = Objects.requireNonNull(defaultGraph, "defaultGraph must not be null");
    }

    public List<Symptom> detect(TelemetrySnapshot snapshot) {
        return detect(snapshot, null, defaultGraph);
    }

    public List<Symptom> detect(TelemetrySnapshot current, TelemetrySnapshot previous) {
        return detect(current, previous, defaultGraph);
    }

    public List<Symptom> detect(TelemetrySnapshot snapshot, DependencyGraph graph) {
        return detect(snapshot, null, graph);
    }

    public List<Symptom> detect(
            TelemetrySnapshot current,
            TelemetrySnapshot previous,
            DependencyGraph graph) {
        Objects.requireNonNull(current, "current snapshot must not be null");
        Objects.requireNonNull(graph, "graph must not be null");

        List<Symptom> symptoms = new ArrayList<>();
        detectUnhealthyHealthChecks(current, graph, symptoms);
        detectFailingServices(current, graph, symptoms);
        if (previous != null) {
            detectRestartCountIncreases(current, previous, graph, symptoms);
        }
        return List.copyOf(symptoms);
    }

    private void detectUnhealthyHealthChecks(
            TelemetrySnapshot current,
            DependencyGraph graph,
            List<Symptom> symptoms) {
        for (HealthCheckResult check : current.healthChecks()) {
            if (check == null || check.healthy()) {
                continue;
            }
            String targetName = check.targetName();
            Set<String> mappedServices = graph.servicesForHealthTarget(targetName);
            String detail = formatHealthCheckDetail(check, graph.healthTargetDefinition(targetName));

            if (mappedServices.isEmpty()) {
                symptoms.add(new Symptom(
                        SymptomType.HEALTH_CHECK_UNHEALTHY,
                        null,
                        targetName,
                        detail));
            } else {
                for (String serviceName : mappedServices) {
                    symptoms.add(new Symptom(
                            SymptomType.HEALTH_CHECK_UNHEALTHY,
                            serviceName,
                            targetName,
                            detail));
                }
            }
        }
    }

    private void detectFailingServices(
            TelemetrySnapshot current,
            DependencyGraph graph,
            List<Symptom> symptoms) {
        for (ServiceStatus status : current.services()) {
            if (status == null || !graph.contains(status.serviceName())) {
                continue;
            }
            String healthTarget = graph.healthTargetOf(status.serviceName()).orElse(null);
            if (status.activeState() == ActiveState.FAILED) {
                symptoms.add(new Symptom(
                        SymptomType.SERVICE_FAILED,
                        status.serviceName(),
                        healthTarget,
                        "Service '" + status.serviceName() + "' is in state FAILED (subState="
                                + status.subState() + ")"));
            } else if (status.activeState() == ActiveState.INACTIVE) {
                symptoms.add(new Symptom(
                        SymptomType.SERVICE_INACTIVE,
                        status.serviceName(),
                        healthTarget,
                        "Service '" + status.serviceName() + "' is in state INACTIVE (subState="
                                + status.subState() + ")"));
            }
        }
    }

    private void detectRestartCountIncreases(
            TelemetrySnapshot current,
            TelemetrySnapshot previous,
            DependencyGraph graph,
            List<Symptom> symptoms) {
        Map<String, ServiceStatus> previousByName = new HashMap<>();
        for (ServiceStatus prev : previous.services()) {
            if (prev != null && prev.serviceName() != null) {
                previousByName.put(prev.serviceName(), prev);
            }
        }

        for (ServiceStatus curr : current.services()) {
            if (curr == null || !graph.contains(curr.serviceName())) {
                continue;
            }
            ServiceStatus prev = previousByName.get(curr.serviceName());
            if (prev != null && curr.restartCount() > prev.restartCount()) {
                String healthTarget = graph.healthTargetOf(curr.serviceName()).orElse(null);
                symptoms.add(new Symptom(
                        SymptomType.RESTART_COUNT_INCREASED,
                        curr.serviceName(),
                        healthTarget,
                        "Service '" + curr.serviceName() + "' restart count increased from "
                                + prev.restartCount() + " to " + curr.restartCount()));
            }
        }
    }

    private String formatHealthCheckDetail(
            HealthCheckResult check,
            Optional<HealthTargetDefinition> targetDef) {
        StringBuilder sb = new StringBuilder();
        sb.append("Health target '").append(check.targetName()).append("' is unhealthy");
        if (check.httpStatus() != null) {
            sb.append(" (HTTP ").append(check.httpStatus()).append(')');
        }
        if (check.errorMessage() != null && !check.errorMessage().isBlank()) {
            sb.append(": ").append(check.errorMessage());
        } else if (targetDef.isPresent()) {
            sb.append(" at ").append(targetDef.get().url());
        }
        return sb.toString();
    }
}
