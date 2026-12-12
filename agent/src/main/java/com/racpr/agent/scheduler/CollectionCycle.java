package com.racpr.agent.scheduler;

import com.racpr.agent.collect.DiskUsageCollector;
import com.racpr.agent.collect.HealthChecker;
import com.racpr.agent.collect.HealthTarget;
import com.racpr.agent.collect.ServiceStateCollector;
import com.racpr.agent.report.SendOutcome;
import com.racpr.agent.report.TelemetryBuffer;
import com.racpr.agent.report.TelemetrySender;
import com.racpr.common.model.ActiveState;
import com.racpr.common.model.DiskUsage;
import com.racpr.common.model.HealthCheckResult;
import com.racpr.common.model.ServiceStatus;
import com.racpr.common.model.TelemetrySnapshot;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Plain (non-Spring) orchestration of one telemetry collection and reporting cycle.
 * Buffers snapshots when the controller is unreachable and flushes oldest-first on recovery.
 */
public class CollectionCycle {

    private static final Logger log = LoggerFactory.getLogger(CollectionCycle.class);

    private final String hostId;
    private final List<String> services;
    private final List<HealthTarget> healthTargets;
    private final ServiceStateCollector serviceStateCollector;
    private final HealthChecker healthChecker;
    private final DiskUsageCollector diskUsageCollector;
    private final TelemetrySender telemetrySender;
    private final TelemetryBuffer telemetryBuffer;
    private final Clock clock;

    public CollectionCycle(
            String hostId,
            List<String> services,
            List<HealthTarget> healthTargets,
            ServiceStateCollector serviceStateCollector,
            HealthChecker healthChecker,
            TelemetrySender telemetrySender,
            TelemetryBuffer telemetryBuffer,
            Clock clock) {
        this(hostId, services, healthTargets, serviceStateCollector, healthChecker,
                List::of, telemetrySender, telemetryBuffer, clock);
    }

    public CollectionCycle(
            String hostId,
            List<String> services,
            List<HealthTarget> healthTargets,
            ServiceStateCollector serviceStateCollector,
            HealthChecker healthChecker,
            DiskUsageCollector diskUsageCollector,
            TelemetrySender telemetrySender,
            TelemetryBuffer telemetryBuffer,
            Clock clock) {
        if (hostId == null || hostId.isBlank()) {
            throw new IllegalArgumentException("hostId must not be blank");
        }
        this.hostId = hostId;
        this.services = List.copyOf(Objects.requireNonNull(services, "services must not be null"));
        this.healthTargets = List.copyOf(Objects.requireNonNull(healthTargets, "healthTargets must not be null"));
        this.serviceStateCollector = Objects.requireNonNull(
                serviceStateCollector, "serviceStateCollector must not be null");
        this.healthChecker = Objects.requireNonNull(healthChecker, "healthChecker must not be null");
        this.diskUsageCollector = Objects.requireNonNull(diskUsageCollector, "diskUsageCollector must not be null");
        this.telemetrySender = Objects.requireNonNull(telemetrySender, "telemetrySender must not be null");
        this.telemetryBuffer = Objects.requireNonNull(telemetryBuffer, "telemetryBuffer must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    public TelemetrySnapshot runOnce() {
        Instant collectedAt = clock.instant();
        List<ServiceStatus> serviceStatuses = collectServices(collectedAt);
        List<HealthCheckResult> healthResults = collectHealthTargets(collectedAt);
        List<DiskUsage> disks = collectDisks();

        TelemetrySnapshot snapshot = new TelemetrySnapshot(
                hostId, collectedAt, serviceStatuses, healthResults, disks);

        if (!flushBuffer()) {
            telemetryBuffer.offer(snapshot);
            return snapshot;
        }

        if (sendSafely(snapshot) == SendOutcome.UNREACHABLE) {
            telemetryBuffer.offer(snapshot);
        }
        return snapshot;
    }

    private List<ServiceStatus> collectServices(Instant fallbackTimestamp) {
        List<ServiceStatus> results = new ArrayList<>(services.size());
        for (String service : services) {
            try {
                results.add(serviceStateCollector.collect(service));
            } catch (RuntimeException e) {
                log.warn("Service state collection failed for {}: {}", service, e.getMessage());
                results.add(new ServiceStatus(service, ActiveState.UNKNOWN, "unknown", 0, fallbackTimestamp));
            }
        }
        return results;
    }

    private List<HealthCheckResult> collectHealthTargets(Instant fallbackTimestamp) {
        List<HealthCheckResult> results = new ArrayList<>(healthTargets.size());
        for (HealthTarget target : healthTargets) {
            try {
                results.add(healthChecker.check(target));
            } catch (RuntimeException e) {
                log.warn("Health check failed for target {}: {}", target.name(), e.getMessage());
                String message = e.getMessage() != null && !e.getMessage().isBlank()
                        ? e.getMessage()
                        : e.getClass().getSimpleName();
                results.add(new HealthCheckResult(
                        target.name(),
                        target.url(),
                        null,
                        0L,
                        false,
                        message,
                        fallbackTimestamp));
            }
        }
        return results;
    }

    private List<DiskUsage> collectDisks() {
        try {
            List<DiskUsage> disks = diskUsageCollector.collect();
            return disks == null ? List.of() : disks;
        } catch (RuntimeException e) {
            log.warn("Disk usage collection failed: {}", e.getMessage());
            return List.of();
        }
    }

    private boolean flushBuffer() {
        while (true) {
            var oldest = telemetryBuffer.peek();
            if (oldest.isEmpty()) {
                return true;
            }
            SendOutcome outcome = sendSafely(oldest.get());
            if (outcome == SendOutcome.UNREACHABLE) {
                return false;
            }
            // Remove on both SENT and REJECTED so a permanently rejected snapshot does not block newer ones.
            telemetryBuffer.poll();
        }
    }

    private SendOutcome sendSafely(TelemetrySnapshot snapshot) {
        try {
            return telemetrySender.send(snapshot);
        } catch (RuntimeException e) {
            log.warn("Unexpected error sending telemetry snapshot: {}", e.getMessage());
            return SendOutcome.UNREACHABLE;
        }
    }
}
