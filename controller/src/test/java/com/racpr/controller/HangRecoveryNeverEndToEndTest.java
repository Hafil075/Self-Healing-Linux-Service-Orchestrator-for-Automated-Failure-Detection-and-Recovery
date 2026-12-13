package com.racpr.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.racpr.common.model.ActiveState;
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
        "racpr.dependencies.path=dependencies-hang-never.yml",
        "policy.whitelist.services=demo-web,racpr-mariadb",
        "policy.hang.consecutive-snapshots=3"
})
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class HangRecoveryNeverEndToEndTest {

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
    void hangWithRestartNeverEscalatesAndQueuesNothing() throws Exception {
        Instant base = Instant.now();

        for (int i = 0; i < 3; i++) {
            Instant at = base.plusSeconds(i);
            TelemetrySnapshot unhealthy = new TelemetrySnapshot(
                    "vm-hang-never",
                    at,
                    List.of(
                            new ServiceStatus("demo-web", ActiveState.ACTIVE, "running", 0, at),
                            new ServiceStatus("racpr-mariadb", ActiveState.ACTIVE, "running", 0, at)),
                    List.of(new HealthCheckResult(
                            "website", "http://localhost:8088/", 500, 15L, false, "HTTP 500", at)));
            mockMvc.perform(post("/api/v1/telemetry")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(unhealthy)))
                    .andExpect(status().isAccepted());
            incidentExecutor.submit(() -> {}).get(5, TimeUnit.SECONDS);
        }

        assertTrue(actionQueue.findByHost("vm-hang-never").isEmpty());
        Incident incident = incidentStore.findByHost("vm-hang-never").getFirst();
        assertEquals(IncidentStatus.ESCALATED, incident.status());
        assertEquals("demo-web", incident.rootCause());
        assertTrue(incident.events().stream().anyMatch(e ->
                "DIAGNOSIS_RECORDED".equals(e.type()) && e.detail().contains("HANG")));
        assertTrue(incident.events().stream().anyMatch(e ->
                "GATE_EVALUATED".equals(e.type())
                        && e.detail().contains("PermissionGate")
                        && e.detail().contains("profile forbids restart")));
    }
}
