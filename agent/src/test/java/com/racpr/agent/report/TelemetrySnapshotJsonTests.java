package com.racpr.agent.report;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.racpr.common.model.ActiveState;
import com.racpr.common.model.DiskUsage;
import com.racpr.common.model.HealthCheckResult;
import com.racpr.common.model.ServiceStatus;
import com.racpr.common.model.TelemetrySnapshot;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest
class TelemetrySnapshotJsonTests {

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void deserializesLegacySnapshotJsonWithoutDisksOrMemoryBytes() throws Exception {
        String legacyJson = """
                {
                  "hostId": "vm-1",
                  "collectedAt": "2026-12-12T08:00:00Z",
                  "services": [
                    {
                      "serviceName": "mysql",
                      "activeState": "ACTIVE",
                      "subState": "running",
                      "restartCount": 0,
                      "observedAt": "2026-12-12T08:00:00Z"
                    }
                  ],
                  "healthChecks": [
                    {
                      "targetName": "website",
                      "url": "http://localhost:8088/",
                      "httpStatus": 200,
                      "latencyMs": 12,
                      "healthy": true,
                      "errorMessage": null,
                      "checkedAt": "2026-12-12T08:00:00Z"
                    }
                  ]
                }
                """;

        TelemetrySnapshot decoded = objectMapper.readValue(legacyJson, TelemetrySnapshot.class);

        assertEquals("vm-1", decoded.hostId());
        assertTrue(decoded.disks().isEmpty());
        assertEquals(1, decoded.services().size());
        assertNull(decoded.services().getFirst().memoryBytes());
    }

    @Test
    void roundTripsSnapshotWithDisksAndMemoryBytes() throws Exception {
        Instant now = Instant.parse("2026-12-12T08:30:00Z");
        TelemetrySnapshot original = new TelemetrySnapshot(
                "vm-1",
                now,
                List.of(new ServiceStatus("demo-web", ActiveState.ACTIVE, "running", 1, now, 52_428_800L)),
                List.of(new HealthCheckResult("website", "http://localhost:8088/", 200, 9L, true, null, now)),
                List.of(new DiskUsage("/var/lib/racpr-demo", 10_000_000L, 4_500_000L)));

        String json = objectMapper.writeValueAsString(original);
        TelemetrySnapshot roundTripped = objectMapper.readValue(json, TelemetrySnapshot.class);

        assertEquals(original, roundTripped);
    }
}
