package com.racpr.controller.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.racpr.common.model.ActiveState;
import com.racpr.common.model.HealthCheckResult;
import com.racpr.common.model.ServiceStatus;
import com.racpr.common.model.TelemetrySnapshot;
import com.racpr.controller.telemetry.TelemetryService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(TelemetryController.class)
class TelemetryControllerWebMvcTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @MockitoBean
    private TelemetryService telemetryService;

    @Test
    void acceptsValidSnapshotWith202AndPreservesInstantFields() throws Exception {
        Instant collectedAt = Instant.parse("2026-12-06T12:00:00Z");
        Instant observedAt = Instant.parse("2026-12-06T11:59:58Z");
        Instant checkedAt = Instant.parse("2026-12-06T11:59:59Z");

        TelemetrySnapshot snapshot = new TelemetrySnapshot(
                "vm-1",
                collectedAt,
                List.of(new ServiceStatus("apache2", ActiveState.ACTIVE, "running", 0, observedAt)),
                List.of(new HealthCheckResult(
                        "website", "http://localhost/health", 200, 14L, true, null, checkedAt)));

        String json = objectMapper.writeValueAsString(snapshot);
        assertTrue(json.contains("\"2026-12-06T12:00:00Z\""), json);
        assertTrue(json.contains("\"2026-12-06T11:59:58Z\""), json);
        assertTrue(json.contains("\"2026-12-06T11:59:59Z\""), json);

        mockMvc.perform(post("/api/v1/telemetry")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json))
                .andExpect(status().isAccepted());

        ArgumentCaptor<TelemetrySnapshot> captor = ArgumentCaptor.forClass(TelemetrySnapshot.class);
        verify(telemetryService).recordSnapshot(captor.capture());

        TelemetrySnapshot received = captor.getValue();
        assertEquals("vm-1", received.hostId());
        assertEquals(collectedAt, received.collectedAt());
        assertEquals(observedAt, received.services().getFirst().observedAt());
        assertEquals(checkedAt, received.healthChecks().getFirst().checkedAt());
    }

    @Test
    void rejectsBlankHostIdWith400() throws Exception {
        String blankHostJson = """
                {
                  "hostId": "   ",
                  "collectedAt": "2026-12-06T12:00:00Z",
                  "services": [],
                  "healthChecks": []
                }
                """;

        mockMvc.perform(post("/api/v1/telemetry")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(blankHostJson))
                .andExpect(status().isBadRequest());

        String emptyHostJson = """
                {
                  "hostId": "",
                  "collectedAt": "2026-12-06T12:00:00Z",
                  "services": [],
                  "healthChecks": []
                }
                """;

        mockMvc.perform(post("/api/v1/telemetry")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(emptyHostJson))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(telemetryService);
    }

    @Test
    void rejectsNullServicesOrHealthChecksWith400() throws Exception {
        String nullServicesJson = """
                {
                  "hostId": "vm-1",
                  "collectedAt": "2026-12-06T12:00:00Z",
                  "services": null,
                  "healthChecks": []
                }
                """;

        mockMvc.perform(post("/api/v1/telemetry")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(nullServicesJson))
                .andExpect(status().isBadRequest());

        String nullHealthChecksJson = """
                {
                  "hostId": "vm-1",
                  "collectedAt": "2026-12-06T12:00:00Z",
                  "services": [],
                  "healthChecks": null
                }
                """;

        mockMvc.perform(post("/api/v1/telemetry")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(nullHealthChecksJson))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(telemetryService);
    }

    @Test
    void rejectsMalformedJsonWith400() throws Exception {
        mockMvc.perform(post("/api/v1/telemetry")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{malformed-json"))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(telemetryService);
    }
}
