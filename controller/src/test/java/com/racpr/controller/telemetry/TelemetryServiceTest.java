package com.racpr.controller.telemetry;

import com.racpr.common.model.ActiveState;
import com.racpr.common.model.HealthCheckResult;
import com.racpr.common.model.ServiceStatus;
import com.racpr.common.model.TelemetrySnapshot;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class TelemetryServiceTest {

    private final TelemetryStore store = new InMemoryTelemetryStore(10);
    private final TelemetryService service = new TelemetryService(store);

    @Test
    void recordsAndQueriesSnapshots() {
        Instant now = Instant.parse("2026-12-06T12:00:00Z");
        TelemetrySnapshot snapshot = new TelemetrySnapshot(
                "vm-1",
                now,
                List.of(new ServiceStatus("apache2", ActiveState.ACTIVE, "running", 0, now)),
                List.of(new HealthCheckResult("website", "http://localhost/health", 200, 10L, true, null, now)));

        service.recordSnapshot(snapshot);

        assertEquals(Optional.of(snapshot), service.latestForHost("vm-1"));
        assertEquals(List.of(snapshot), service.recentForHost("vm-1", 5));
    }

    @Test
    void rejectsNullSnapshotOrBlankHostId() {
        Instant now = Instant.parse("2026-12-06T12:00:00Z");
        assertThrows(IllegalArgumentException.class, () -> service.recordSnapshot(null));
        assertThrows(IllegalArgumentException.class,
                () -> service.recordSnapshot(new TelemetrySnapshot("  ", now, List.of(), List.of())));
    }
}
