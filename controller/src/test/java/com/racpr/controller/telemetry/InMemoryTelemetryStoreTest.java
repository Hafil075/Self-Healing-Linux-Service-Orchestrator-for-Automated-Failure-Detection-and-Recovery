package com.racpr.controller.telemetry;

import com.racpr.common.model.ActiveState;
import com.racpr.common.model.HealthCheckResult;
import com.racpr.common.model.ServiceStatus;
import com.racpr.common.model.TelemetrySnapshot;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InMemoryTelemetryStoreTest {

    @Test
    void returnsLatestAndRecentInNewestFirstOrder() {
        InMemoryTelemetryStore store = new InMemoryTelemetryStore(10);
        TelemetrySnapshot s1 = snapshot("vm-1", Instant.parse("2026-12-06T12:00:00Z"));
        TelemetrySnapshot s2 = snapshot("vm-1", Instant.parse("2026-12-06T12:00:10Z"));
        TelemetrySnapshot s3 = snapshot("vm-1", Instant.parse("2026-12-06T12:00:20Z"));

        store.save(s1);
        store.save(s2);
        store.save(s3);

        assertEquals(Optional.of(s3), store.latestForHost("vm-1"));
        assertEquals(List.of(s3, s2), store.recentForHost("vm-1", 2));
        assertEquals(List.of(s3, s2, s1), store.recentForHost("vm-1", 10));
        assertEquals(List.of(), store.recentForHost("vm-1", 0));
    }

    @Test
    void evictsOldestSnapshotsWhenBoundExceeded() {
        InMemoryTelemetryStore store = new InMemoryTelemetryStore(3);
        TelemetrySnapshot s1 = snapshot("vm-1", Instant.parse("2026-12-06T12:00:00Z"));
        TelemetrySnapshot s2 = snapshot("vm-1", Instant.parse("2026-12-06T12:00:10Z"));
        TelemetrySnapshot s3 = snapshot("vm-1", Instant.parse("2026-12-06T12:00:20Z"));
        TelemetrySnapshot s4 = snapshot("vm-1", Instant.parse("2026-12-06T12:00:30Z"));

        store.save(s1);
        store.save(s2);
        store.save(s3);
        store.save(s4);

        assertEquals(Optional.of(s4), store.latestForHost("vm-1"));
        assertEquals(List.of(s4, s3, s2), store.recentForHost("vm-1", 10));
    }

    @Test
    void isolatesHostsAndHandlesUnknownLookups() {
        InMemoryTelemetryStore store = new InMemoryTelemetryStore(5);
        TelemetrySnapshot vm1 = snapshot("vm-1", Instant.parse("2026-12-06T12:00:00Z"));
        TelemetrySnapshot vm2 = snapshot("vm-2", Instant.parse("2026-12-06T12:00:05Z"));

        store.save(vm1);
        store.save(vm2);

        assertEquals(Optional.of(vm1), store.latestForHost("vm-1"));
        assertEquals(Optional.of(vm2), store.latestForHost("vm-2"));
        assertEquals(Optional.empty(), store.latestForHost("unknown"));
        assertEquals(Optional.empty(), store.latestForHost(null));
        assertEquals(List.of(), store.recentForHost("unknown", 5));
        assertEquals(List.of(), store.recentForHost("  ", 5));
    }

    @Test
    void rejectsInvalidArguments() {
        assertThrows(IllegalArgumentException.class, () -> new InMemoryTelemetryStore(0));
        assertThrows(IllegalArgumentException.class, () -> new InMemoryTelemetryStore(-1));

        InMemoryTelemetryStore store = new InMemoryTelemetryStore(5);
        assertThrows(IllegalArgumentException.class, () -> store.save(null));
        assertThrows(IllegalArgumentException.class, () -> store.save(snapshot("  ", Instant.now())));
        assertThrows(IllegalArgumentException.class, () -> store.recentForHost("vm-1", -1));
    }

    @Test
    void handlesConcurrentWritesAndReadsWithinBound() throws Exception {
        int capacity = 25;
        int writers = 8;
        int writesPerWriter = 50;
        InMemoryTelemetryStore store = new InMemoryTelemetryStore(capacity);

        CountDownLatch startGate = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(writers + 2);
        try {
            List<Callable<Void>> tasks = new ArrayList<>();
            Instant base = Instant.parse("2026-12-06T12:00:00Z");

            for (int w = 0; w < writers; w++) {
                final int workerId = w;
                tasks.add(() -> {
                    startGate.await();
                    for (int i = 0; i < writesPerWriter; i++) {
                        store.save(snapshot("vm-1", base.plusSeconds((long) workerId * 100 + i)));
                        store.save(snapshot("vm-2", base.plusSeconds(i)));
                    }
                    return null;
                });
            }

            for (int r = 0; r < 2; r++) {
                tasks.add(() -> {
                    startGate.await();
                    for (int i = 0; i < 100; i++) {
                        store.latestForHost("vm-1");
                        List<TelemetrySnapshot> recent = store.recentForHost("vm-1", capacity + 10);
                        assertTrue(recent.size() <= capacity);
                    }
                    return null;
                });
            }

            List<Future<Void>> futures = new ArrayList<>();
            for (Callable<Void> task : tasks) {
                futures.add(pool.submit(task));
            }
            startGate.countDown();
            for (Future<Void> future : futures) {
                future.get(10, TimeUnit.SECONDS);
            }

            assertTrue(store.latestForHost("vm-1").isPresent());
            assertEquals(capacity, store.recentForHost("vm-1", 100).size());
            assertEquals(capacity, store.recentForHost("vm-2", 100).size());
        } finally {
            pool.shutdownNow();
            pool.awaitTermination(5, TimeUnit.SECONDS);
        }
    }

    private static TelemetrySnapshot snapshot(String hostId, Instant at) {
        return new TelemetrySnapshot(
                hostId,
                at,
                List.of(new ServiceStatus("mysql", ActiveState.ACTIVE, "running", 0, at)),
                List.of(new HealthCheckResult("website", "http://localhost/health", 200, 8L, true, null, at)));
    }
}
