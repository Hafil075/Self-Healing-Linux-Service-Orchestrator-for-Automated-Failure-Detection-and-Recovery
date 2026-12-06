package com.racpr.controller.policy;

import com.racpr.common.model.ServiceStatus;
import com.racpr.common.model.TelemetrySnapshot;
import com.racpr.controller.dependency.DependencyGraph;
import com.racpr.controller.diagnosis.Diagnosis;
import com.racpr.controller.incident.Incident;

import java.util.Objects;
import java.util.Optional;

/**
 * Contextual inputs supplied to {@link SafetyGate}s and risk evaluation.
 */
public record IncidentContext(
        Incident incident,
        TelemetrySnapshot snapshot,
        Diagnosis diagnosis,
        DependencyGraph dependencyGraph) {

    public IncidentContext {
        Objects.requireNonNull(snapshot, "snapshot must not be null");
        Objects.requireNonNull(diagnosis, "diagnosis must not be null");
        Objects.requireNonNull(dependencyGraph, "dependencyGraph must not be null");
    }

    public Optional<ServiceStatus> serviceStatus(String serviceName) {
        if (serviceName == null) {
            return Optional.empty();
        }
        for (ServiceStatus status : snapshot.services()) {
            if (status != null && serviceName.equals(status.serviceName())) {
                return Optional.of(status);
            }
        }
        return Optional.empty();
    }
}
