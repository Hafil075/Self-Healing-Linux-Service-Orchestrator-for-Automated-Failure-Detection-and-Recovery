package com.racpr.common.model;

import java.time.Instant;
import java.util.List;

public record TelemetrySnapshot(
        String hostId,
        Instant collectedAt,
        List<ServiceStatus> services,
        List<HealthCheckResult> healthChecks,
        List<DiskUsage> disks) {

    public TelemetrySnapshot {
        services = List.copyOf(services);
        healthChecks = List.copyOf(healthChecks);
        disks = disks == null ? List.of() : List.copyOf(disks);
    }

    public TelemetrySnapshot(
            String hostId,
            Instant collectedAt,
            List<ServiceStatus> services,
            List<HealthCheckResult> healthChecks) {
        this(hostId, collectedAt, services, healthChecks, List.of());
    }
}
