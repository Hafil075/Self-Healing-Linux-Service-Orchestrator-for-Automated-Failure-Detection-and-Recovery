package com.racpr.common.model;

import java.time.Instant;
import java.util.List;

public record TelemetrySnapshot(
        String hostId,
        Instant collectedAt,
        List<ServiceStatus> services,
        List<HealthCheckResult> healthChecks) {

    public TelemetrySnapshot {
        services = List.copyOf(services);
        healthChecks = List.copyOf(healthChecks);
    }
}
