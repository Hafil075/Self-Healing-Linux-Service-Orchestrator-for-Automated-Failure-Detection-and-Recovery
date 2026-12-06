package com.racpr.controller.telemetry;

import com.racpr.common.model.TelemetrySnapshot;
import com.racpr.controller.incident.IncidentService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutorService;

/**
 * Validates and persists incoming telemetry snapshots, then asynchronously submits incident processing.
 */
@Service
public class TelemetryService {

    private static final Logger log = LoggerFactory.getLogger(TelemetryService.class);

    private final TelemetryStore telemetryStore;
    private final IncidentService incidentService;
    private final ExecutorService incidentExecutor;

    public TelemetryService(TelemetryStore telemetryStore) {
        this(telemetryStore, null, null);
    }

    @Autowired
    public TelemetryService(
            TelemetryStore telemetryStore,
            IncidentService incidentService,
            @Qualifier("incidentExecutor") ExecutorService incidentExecutor) {
        this.telemetryStore = telemetryStore;
        this.incidentService = incidentService;
        this.incidentExecutor = incidentExecutor;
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

        if (incidentExecutor != null && incidentService != null) {
            incidentExecutor.execute(() -> processSafely(snapshot));
        }
    }

    private void processSafely(TelemetrySnapshot snapshot) {
        try {
            incidentService.process(snapshot);
        } catch (Exception ex) {
            log.error("Async incident processing failed for host {}", snapshot.hostId(), ex);
        }
    }

    public Optional<TelemetrySnapshot> latestForHost(String hostId) {
        return telemetryStore.latestForHost(hostId);
    }

    public List<TelemetrySnapshot> recentForHost(String hostId, int limit) {
        return telemetryStore.recentForHost(hostId, limit);
    }
}
