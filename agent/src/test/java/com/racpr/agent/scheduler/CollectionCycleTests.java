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
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CollectionCycleTests {

    private static final Instant T1 = Instant.parse("2026-12-06T12:00:00Z");
    private static final Instant T2 = Instant.parse("2026-12-06T12:00:10Z");
    private static final Instant T3 = Instant.parse("2026-12-06T12:00:20Z");

    @Test
    void collectsAllServicesAndHealthTargetsAndSendsSnapshot() {
        Clock clock = Clock.fixed(T1, ZoneOffset.UTC);
        ServiceStateCollector stateCollector = service -> switch (service) {
            case "apache2" -> new ServiceStatus("apache2", ActiveState.ACTIVE, "running", 0, T1);
            case "mysql" -> new ServiceStatus("mysql", ActiveState.INACTIVE, "dead", 2, T1);
            default -> throw new IllegalArgumentException("Unexpected service: " + service);
        };
        HealthChecker healthChecker = target -> new HealthCheckResult(
                target.name(), target.url(), 200, 15L, true, null, T1);

        List<TelemetrySnapshot> sent = new ArrayList<>();
        TelemetrySender sender = snapshot -> {
            sent.add(snapshot);
            return SendOutcome.SENT;
        };
        TelemetryBuffer buffer = new TelemetryBuffer();

        CollectionCycle cycle = new CollectionCycle(
                "vm-1",
                List.of("apache2", "mysql"),
                List.of(new HealthTarget("website", "http://localhost/", 2000)),
                stateCollector,
                healthChecker,
                sender,
                buffer,
                clock);

        TelemetrySnapshot snapshot = cycle.runOnce();

        assertEquals("vm-1", snapshot.hostId());
        assertEquals(T1, snapshot.collectedAt());
        assertEquals(2, snapshot.services().size());
        assertEquals(ActiveState.ACTIVE, snapshot.services().get(0).activeState());
        assertEquals(ActiveState.INACTIVE, snapshot.services().get(1).activeState());
        assertEquals(1, snapshot.healthChecks().size());
        assertTrue(snapshot.healthChecks().getFirst().healthy());
        assertEquals(List.of(snapshot), sent);
        assertEquals(0, buffer.size());
    }

    @Test
    void failingCollectorDoesNotAbortCycle() {
        Clock clock = Clock.fixed(T1, ZoneOffset.UTC);
        ServiceStateCollector stateCollector = service -> {
            if ("apache2".equals(service)) {
                throw new RuntimeException("simulated collector failure");
            }
            return new ServiceStatus(service, ActiveState.ACTIVE, "running", 0, T1);
        };
        HealthChecker healthChecker = target -> {
            if ("website".equals(target.name())) {
                throw new RuntimeException("simulated health check failure");
            }
            return new HealthCheckResult(target.name(), target.url(), 200, 5L, true, null, T1);
        };

        List<TelemetrySnapshot> sent = new ArrayList<>();
        TelemetrySender sender = snapshot -> {
            sent.add(snapshot);
            return SendOutcome.SENT;
        };

        CollectionCycle cycle = new CollectionCycle(
                "vm-1",
                List.of("apache2", "mysql"),
                List.of(
                        new HealthTarget("website", "http://localhost/", 2000),
                        new HealthTarget("api", "http://localhost/api", 2000)),
                stateCollector,
                healthChecker,
                sender,
                new TelemetryBuffer(),
                clock);

        TelemetrySnapshot snapshot = cycle.runOnce();

        assertEquals(2, snapshot.services().size());
        assertEquals(ActiveState.UNKNOWN, snapshot.services().get(0).activeState());
        assertEquals(ActiveState.ACTIVE, snapshot.services().get(1).activeState());

        assertEquals(2, snapshot.healthChecks().size());
        HealthCheckResult failedHealth = snapshot.healthChecks().get(0);
        assertFalse(failedHealth.healthy());
        assertNull(failedHealth.httpStatus());
        assertTrue(failedHealth.errorMessage().contains("simulated health check failure"));
        assertTrue(snapshot.healthChecks().get(1).healthy());

        assertEquals(1, sent.size());
    }

    @Test
    void buffersWhenUnreachableAndFlushesOldestFirstOnRecovery() {
        MutableClock clock = new MutableClock(T1);
        ServiceStateCollector stateCollector = service ->
                new ServiceStatus(service, ActiveState.ACTIVE, "running", 0, clock.instant());
        HealthChecker healthChecker = target ->
                new HealthCheckResult(target.name(), target.url(), 200, 10L, true, null, clock.instant());

        List<TelemetrySnapshot> sent = new ArrayList<>();
        AtomicReference<SendOutcome> nextOutcome = new AtomicReference<>(SendOutcome.UNREACHABLE);
        TelemetrySender sender = snapshot -> {
            SendOutcome outcome = nextOutcome.get();
            if (outcome == SendOutcome.SENT) {
                sent.add(snapshot);
            }
            return outcome;
        };
        TelemetryBuffer buffer = new TelemetryBuffer();

        CollectionCycle cycle = new CollectionCycle(
                "vm-1",
                List.of("mysql"),
                List.of(new HealthTarget("website", "http://localhost/", 2000)),
                stateCollector,
                healthChecker,
                sender,
                buffer,
                clock);

        // Two cycles while controller is unreachable.
        cycle.runOnce();
        clock.setInstant(T2);
        cycle.runOnce();

        assertTrue(sent.isEmpty());
        assertEquals(2, buffer.size());

        // Controller comes back on the third cycle.
        clock.setInstant(T3);
        nextOutcome.set(SendOutcome.SENT);
        cycle.runOnce();

        assertEquals(0, buffer.size());
        assertEquals(3, sent.size());
        assertEquals(T1, sent.get(0).collectedAt());
        assertEquals(T2, sent.get(1).collectedAt());
        assertEquals(T3, sent.get(2).collectedAt());
    }

    @Test
    void includesDiskUsagesAndSurvivesThrowingDiskCollector() {
        Clock clock = Clock.fixed(T1, ZoneOffset.UTC);
        ServiceStateCollector stateCollector = service ->
                new ServiceStatus(service, ActiveState.ACTIVE, "running", 0, T1);
        HealthChecker healthChecker = target ->
                new HealthCheckResult(target.name(), target.url(), 200, 5L, true, null, T1);
        DiskUsage expectedDisk = new DiskUsage("/var/lib/racpr-demo", 1000L, 400L);

        List<TelemetrySnapshot> sent = new ArrayList<>();
        TelemetrySender sender = snapshot -> {
            sent.add(snapshot);
            return SendOutcome.SENT;
        };

        CollectionCycle cycleWithDisks = new CollectionCycle(
                "vm-1",
                List.of("mysql"),
                List.of(new HealthTarget("website", "http://localhost/", 2000)),
                stateCollector,
                healthChecker,
                () -> List.of(expectedDisk),
                sender,
                new TelemetryBuffer(),
                clock);

        TelemetrySnapshot withDisks = cycleWithDisks.runOnce();
        assertEquals(List.of(expectedDisk), withDisks.disks());

        DiskUsageCollector throwingDiskCollector = () -> {
            throw new RuntimeException("simulated disk failure");
        };
        CollectionCycle cycleWithFailingDisks = new CollectionCycle(
                "vm-1",
                List.of("mysql"),
                List.of(new HealthTarget("website", "http://localhost/", 2000)),
                stateCollector,
                healthChecker,
                throwingDiskCollector,
                sender,
                new TelemetryBuffer(),
                clock);

        TelemetrySnapshot withoutDisks = cycleWithFailingDisks.runOnce();
        assertTrue(withoutDisks.disks().isEmpty());
        assertEquals(1, withoutDisks.services().size());
        assertEquals(1, withoutDisks.healthChecks().size());
        assertEquals(2, sent.size());
    }

    private static final class MutableClock extends Clock {
        private Instant current;

        private MutableClock(Instant initial) {
            this.current = initial;
        }

        void setInstant(Instant instant) {
            this.current = instant;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return current;
        }
    }
}
