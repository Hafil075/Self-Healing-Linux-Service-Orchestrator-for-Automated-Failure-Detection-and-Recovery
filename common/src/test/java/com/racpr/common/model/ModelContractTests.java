package com.racpr.common.model;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModelContractTests {

    @Test
    void constructsRecordsAndEnumValues() {
        Instant now = Instant.parse("2026-12-06T12:00:00Z");

        ServiceStatus mysql = new ServiceStatus("mysql", ActiveState.ACTIVE, "running", 0, now);
        assertEquals("mysql", mysql.serviceName());
        assertEquals(ActiveState.ACTIVE, mysql.activeState());
        assertEquals("running", mysql.subState());
        assertEquals(0, mysql.restartCount());
        assertEquals(now, mysql.observedAt());

        HealthCheckResult website = new HealthCheckResult(
                "website", "http://localhost/health", 200, 12L, true, null, now);
        assertEquals("website", website.targetName());
        assertEquals("http://localhost/health", website.url());
        assertEquals(200, website.httpStatus());
        assertEquals(12L, website.latencyMs());
        assertTrue(website.healthy());
        assertNull(website.errorMessage());
        assertEquals(now, website.checkedAt());

        TelemetrySnapshot snapshot = new TelemetrySnapshot("vm-1", now, List.of(mysql), List.of(website));
        assertEquals("vm-1", snapshot.hostId());
        assertEquals(now, snapshot.collectedAt());
        assertEquals(List.of(mysql), snapshot.services());
        assertEquals(List.of(website), snapshot.healthChecks());
        assertEquals(6, ActiveState.values().length);
    }

    @Test
    void telemetrySnapshotListsAreDefensiveAndImmutable() {
        Instant now = Instant.parse("2026-12-06T12:00:00Z");
        ServiceStatus service = new ServiceStatus("apache2", ActiveState.ACTIVE, "running", 1, now);
        HealthCheckResult check = new HealthCheckResult(
                "website", "http://localhost/health", 200, 5L, true, null, now);

        List<ServiceStatus> mutableServices = new ArrayList<>();
        mutableServices.add(service);
        List<HealthCheckResult> mutableChecks = new ArrayList<>();
        mutableChecks.add(check);

        TelemetrySnapshot snapshot = new TelemetrySnapshot("vm-1", now, mutableServices, mutableChecks);

        // Mutating the caller's lists must not mutate the snapshot.
        mutableServices.clear();
        mutableChecks.clear();

        assertEquals(1, snapshot.services().size());
        assertEquals(1, snapshot.healthChecks().size());

        ServiceStatus extraService = new ServiceStatus("mysql", ActiveState.INACTIVE, "dead", 0, now);
        HealthCheckResult extraCheck = new HealthCheckResult(
                "api", "http://localhost/api", 503, 15L, false, "HTTP 503", now);

        assertThrows(UnsupportedOperationException.class, () -> snapshot.services().add(extraService));
        assertThrows(UnsupportedOperationException.class, () -> snapshot.healthChecks().add(extraCheck));
    }

    @Test
    void healthCheckResultAllowsNullHttpStatusWhenNoResponse() {
        Instant now = Instant.parse("2026-12-06T12:00:00Z");
        HealthCheckResult result = new HealthCheckResult(
                "website", "http://localhost/health", null, 2000L, false, "Connection refused", now);

        assertNull(result.httpStatus());
        assertFalse(result.healthy());
        assertEquals("Connection refused", result.errorMessage());
        assertEquals(2000L, result.latencyMs());
    }
}
