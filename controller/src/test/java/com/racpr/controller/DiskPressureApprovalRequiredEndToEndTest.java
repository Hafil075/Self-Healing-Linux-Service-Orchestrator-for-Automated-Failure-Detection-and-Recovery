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
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "racpr.dependencies.path=dependencies-arch.yml",
        "policy.whitelist.services=demo-web,racpr-mariadb",
        "policy.auto-approve=START_SERVICE"
})
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class DiskPressureApprovalRequiredEndToEndTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    @Qualifier("incidentExecutor")
    private ExecutorService incidentExecutor;

    @Autowired
    private ActionQueue actionQueue;

    @Autowired
    private IncidentStore incidentStore;

    @Test
    void diskPressureWithoutCleanPathAutoApproveEscalatesAndQueuesNothing() throws Exception {
        Instant now = Instant.now();
        TelemetrySnapshot diskFull = new TelemetrySnapshot(
                "vm-disk-approval",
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

        assertTrue(actionQueue.findByHost("vm-disk-approval").isEmpty());
        Incident incident = incidentStore.findByHost("vm-disk-approval").getFirst();
        assertEquals(IncidentStatus.PENDING_APPROVAL, incident.status());
        assertTrue(incident.events().stream().anyMatch(e -> "APPROVAL_REQUESTED".equals(e.type())));
        assertTrue(incident.events().stream().anyMatch(e ->
                "GATE_EVALUATED".equals(e.type())
                        && e.detail().contains("CLEAN_PATH(demo-web)")
                        && e.detail().contains("PermissionGate")
                        && e.detail().contains("requires administrator approval")));
    }
}
