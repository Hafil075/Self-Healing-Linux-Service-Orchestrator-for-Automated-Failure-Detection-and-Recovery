package com.racpr.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.racpr.common.model.ActiveState;
import com.racpr.common.model.DiskUsage;
import com.racpr.common.model.HealthCheckResult;
import com.racpr.common.model.ServiceStatus;
import com.racpr.common.model.TelemetrySnapshot;
import com.racpr.controller.incident.Incident;
import com.racpr.controller.incident.IncidentStatus;
import com.racpr.controller.incident.IncidentStore;
import com.racpr.controller.recovery.ActionQueue;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "racpr.dependencies.path=dependencies-arch.yml",
        "policy.whitelist.services=demo-web,racpr-mariadb",
        "policy.auto-approve=START_SERVICE",
        "racpr.approval.expiry-check-enabled=false",
        "racpr.audit.path="
})
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class ApprovalEndpointsEndToEndTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    @Qualifier("incidentExecutor")
    private ExecutorService incidentExecutor;

    @Autowired
    private IncidentStore incidentStore;

    @Autowired
    private ActionQueue actionQueue;

    @Test
    void approveAndRejectEndpointsReturnExpectedHttpStatusesAndGateRecheckFailureBody() throws Exception {
        Instant now = Instant.now();
        TelemetrySnapshot diskFull = new TelemetrySnapshot(
                "vm-http-app",
                now,
                List.of(
                        new ServiceStatus("demo-web", ActiveState.ACTIVE, "running", 0, now),
                        new ServiceStatus("racpr-mariadb", ActiveState.ACTIVE, "running", 0, now)),
                List.of(new HealthCheckResult("website", "http://localhost:8088/", 200, 10L, true, null, now)),
                List.of(new DiskUsage("/var/lib/racpr-demo", 1000L, 950L)));

        mockMvc.perform(post("/api/v1/telemetry")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(diskFull)))
                .andExpect(status().isAccepted());
        incidentExecutor.submit(() -> {}).get(5, TimeUnit.SECONDS);

        Incident pending = incidentStore.findByHost("vm-http-app").getFirst();
        assertEquals(IncidentStatus.PENDING_APPROVAL, pending.status());

        // Reject with comment
        mockMvc.perform(post("/api/v1/incidents/" + pending.id() + "/reject")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"comment\":\"hold off\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ESCALATED"));

        // Second reject/approve on non-PENDING_APPROVAL -> 409
        mockMvc.perform(post("/api/v1/incidents/" + pending.id() + "/approve"))
                .andExpect(status().isConflict());

        // Unknown incident ID -> 404
        mockMvc.perform(post("/api/v1/incidents/missing-id/approve"))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/v1/incidents/missing-id/reject"))
                .andExpect(status().isNotFound());

        // New host: approve fails PreconditionGate after disk clears -> 409 with gate name in body
        mockMvc.perform(post("/api/v1/telemetry")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new TelemetrySnapshot(
                                "vm-http-gate-fail",
                                now,
                                diskFull.services(),
                                diskFull.healthChecks(),
                                List.of(new DiskUsage("/var/lib/racpr-demo", 1000L, 950L))))))
                .andExpect(status().isAccepted());
        incidentExecutor.submit(() -> {}).get(5, TimeUnit.SECONDS);

        Incident pending2 = incidentStore.findByHost("vm-http-gate-fail").getFirst();
        assertEquals(IncidentStatus.PENDING_APPROVAL, pending2.status());

        mockMvc.perform(post("/api/v1/telemetry")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new TelemetrySnapshot(
                                "vm-http-gate-fail",
                                now.plusSeconds(5),
                                diskFull.services(),
                                diskFull.healthChecks(),
                                List.of(new DiskUsage("/var/lib/racpr-demo", 1000L, 400L))))))
                .andExpect(status().isAccepted());
        incidentExecutor.submit(() -> {}).get(5, TimeUnit.SECONDS);

        mockMvc.perform(post("/api/v1/incidents/" + pending2.id() + "/approve"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").exists())
                .andExpect(jsonPath("$.failedGates[0]").value("PreconditionGate"));

        assertTrue(actionQueue.findByHost("vm-http-gate-fail").isEmpty());
    }
}
