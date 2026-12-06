package com.racpr.controller.telemetry;

import com.racpr.common.model.TelemetrySnapshot;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.Iterator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thread-safe, per-host bounded in-memory {@link TelemetryStore}.
 *
 * <p>Retains the most recent {@code maxSnapshotsPerHost} snapshots per host in newest-first order.
 */
@Component
public class InMemoryTelemetryStore implements TelemetryStore {

    public static final int DEFAULT_MAX_SNAPSHOTS_PER_HOST = 100;

    private final int maxSnapshotsPerHost;
    private final ConcurrentHashMap<String, HostBuffer> buffers = new ConcurrentHashMap<>();

    public InMemoryTelemetryStore() {
        this(DEFAULT_MAX_SNAPSHOTS_PER_HOST);
    }

    @Autowired
    public InMemoryTelemetryStore(
            @Value("${racpr.telemetry.max-snapshots-per-host:100}") int maxSnapshotsPerHost) {
        if (maxSnapshotsPerHost <= 0) {
            throw new IllegalArgumentException("maxSnapshotsPerHost must be positive");
        }
        this.maxSnapshotsPerHost = maxSnapshotsPerHost;
    }

    @Override
    public void save(TelemetrySnapshot snapshot) {
        if (snapshot == null) {
            throw new IllegalArgumentException("TelemetrySnapshot must not be null");
        }
        if (snapshot.hostId() == null || snapshot.hostId().isBlank()) {
            throw new IllegalArgumentException("hostId must not be blank");
        }
        HostBuffer buffer = buffers.computeIfAbsent(
                snapshot.hostId(), ignored -> new HostBuffer(maxSnapshotsPerHost));
        buffer.add(snapshot);
    }

    @Override
    public Optional<TelemetrySnapshot> latestForHost(String hostId) {
        if (hostId == null || hostId.isBlank()) {
            return Optional.empty();
        }
        HostBuffer buffer = buffers.get(hostId);
        return buffer == null ? Optional.empty() : buffer.latest();
    }

    @Override
    public List<TelemetrySnapshot> recentForHost(String hostId, int limit) {
        if (limit < 0) {
            throw new IllegalArgumentException("limit must not be negative");
        }
        if (limit == 0 || hostId == null || hostId.isBlank()) {
            return List.of();
        }
        HostBuffer buffer = buffers.get(hostId);
        return buffer == null ? List.of() : buffer.recent(limit);
    }

    private static final class HostBuffer {
        private final int capacity;
        private final Deque<TelemetrySnapshot> snapshots;

        private HostBuffer(int capacity) {
            this.capacity = capacity;
            this.snapshots = new ArrayDeque<>(capacity);
        }

        synchronized void add(TelemetrySnapshot snapshot) {
            snapshots.addFirst(snapshot);
            while (snapshots.size() > capacity) {
                snapshots.removeLast();
            }
        }

        synchronized Optional<TelemetrySnapshot> latest() {
            return Optional.ofNullable(snapshots.peekFirst());
        }

        synchronized List<TelemetrySnapshot> recent(int limit) {
            int count = Math.min(limit, snapshots.size());
            List<TelemetrySnapshot> result = new ArrayList<>(count);
            Iterator<TelemetrySnapshot> it = snapshots.iterator();
            for (int i = 0; i < count && it.hasNext(); i++) {
                result.add(it.next());
            }
            return List.copyOf(result);
        }
    }
}
