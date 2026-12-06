package com.racpr.controller.telemetry;

import com.racpr.common.model.TelemetrySnapshot;

import java.util.List;
import java.util.Optional;

/**
 * Storage contract for incoming agent telemetry snapshots.
 */
public interface TelemetryStore {

    /**
     * Persists a snapshot for its host.
     */
    void save(TelemetrySnapshot snapshot);

    /**
     * Returns the most recently stored snapshot for {@code hostId}, if any.
     */
    Optional<TelemetrySnapshot> latestForHost(String hostId);

    /**
     * Returns up to {@code limit} most recently stored snapshots for {@code hostId}, newest first.
     */
    List<TelemetrySnapshot> recentForHost(String hostId, int limit);
}
