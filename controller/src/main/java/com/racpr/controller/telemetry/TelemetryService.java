package com.racpr.controller.telemetry;

import com.racpr.common.model.TelemetrySnapshot;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Optional;

/**
 * Validates and persists incoming telemetry snapshots without synchronously triggering recovery.
 */
@Service
public class TelemetryService {

    private final TelemetryStore telemetryStore;

    public TelemetryService(TelemetryStore telemetryStore) {
        this.telemetryStore = telemetryStore;
    }

    public void recordSnapshot(TelemetrySnapshot snapshot) {
        if (snapshot == null) {
            throw new IllegalArgumentException("TelemetrySnapshot must not be null");
        }
        if (snapshot.hostId() == null || snapshot.hostId().isBlank()) {
            throw new IllegalArgumentException("hostId must not be blank");
        }
        if (snapshot.services() == null) {
            throw new IllegalArgumentException("services must not be null");
        }
        if (snapshot.healthChecks() == null) {
            throw new IllegalArgumentException("healthChecks must not be null");
        }
        telemetryStore.save(snapshot);
    }

    public Optional<TelemetrySnapshot> latestForHost(String hostId) {
        return telemetryStore.latestForHost(hostId);
    }

    public List<TelemetrySnapshot> recentForHost(String hostId, int limit) {
        return telemetryStore.recentForHost(hostId, limit);
    }
}
