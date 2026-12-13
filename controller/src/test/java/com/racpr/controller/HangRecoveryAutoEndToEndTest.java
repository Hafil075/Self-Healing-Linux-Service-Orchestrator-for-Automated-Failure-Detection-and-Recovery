package com.racpr.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.racpr.common.model.ActionCommand;
import com.racpr.common.model.ActionResult;
import com.racpr.common.model.ActionType;
import com.racpr.common.model.ActiveState;
import com.racpr.common.model.HealthCheckResult;
import com.racpr.common.model.ServiceStatus;
import com.racpr.common.model.TelemetrySnapshot;
import com.racpr.controller.incident.Incident;
import com.racpr.controller.incident.IncidentStatus;
import com.racpr.controller.incident.IncidentStore;
import com.racpr.controller.recovery.ActionQueue;
import com.racpr.controller.recovery.QueuedAction;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "racpr.dependencies.path=dependencies-hang-auto.yml",
        "policy.whitelist.services=demo-web,racpr-mariadb",
        "policy.hang.consecutive-snapshots=3"
})
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class HangRecoveryAutoEndToEndTest {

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
    void hangWithAutoRestartQueuesOneRestartAfterConsecutiveThresholdAndResolves() throws Exception {
        Instant base = Instant.now();

        // First two snapshots: below threshold -> nothing queued yet
        postSnapshot(unhealthySnapshot("vm-hang-auto", base));
        postSnapshot(unhealthySnapshot("vm-hang-auto", base.plusSeconds(1)));
        assertTrue(actionQueue.findByHost("vm-hang-auto").isEmpty());

        // Third consecutive unhealthy snapshot -> HANG -> 1 RESTART_SERVICE(demo-web) queued
        postSnapshot(unhealthySnapshot("vm-hang-auto", base.plusSeconds(2)));
        List<QueuedAction> queued = actionQueue.findByHost("vm-hang-auto");
        assertEquals(1, queued.size());
        ActionCommand cmd = queued.getFirst().command();
        assertEquals(ActionType.RESTART_SERVICE, cmd.type());
        assertEquals("demo-web", cmd.targetService());

        mockMvc.perform(get("/api/v1/agents/vm-hang-auto/actions/pending"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1));

        ActionResult result = new ActionResult(cmd.actionId(), true, "restarted demo-web", 120L, base.plusSeconds(3));
        mockMvc.perform(post("/api/v1/actions/" + cmd.actionId() + "/result")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(result)))
                .andExpect(status().isOk());

        // Healthy window -> RESOLVED
        postSnapshot(healthySnapshot("vm-hang-auto", base.plusSeconds(5)));
        postSnapshot(healthySnapshot("vm-hang-auto", base.plusSeconds(36)));

        Incident resolved = incidentStore.findByHost("vm-hang-auto").getFirst();
        assertEquals(IncidentStatus.RESOLVED, resolved.status());
        assertTrue(resolved.events().stream().anyMatch(e ->
                "DIAGNOSIS_RECORDED".equals(e.type()) && e.detail().contains("HANG")));
        assertTrue(resolved.events().stream().anyMatch(e -> "VERIFICATION_PASSED".equals(e.type())));
    }

    private static TelemetrySnapshot unhealthySnapshot(String hostId, Instant at) {
        return new TelemetrySnapshot(
                hostId,
                at,
                List.of(
                        new ServiceStatus("demo-web", ActiveState.ACTIVE, "running", 0, at),
                        new ServiceStatus("racpr-mariadb", ActiveState.ACTIVE, "running", 0, at)),
                List.of(new HealthCheckResult("website", "http://localhost:8088/", 500, 15L, false, "HTTP 500", at)));
    }

    private static TelemetrySnapshot healthySnapshot(String hostId, Instant at) {
        return new TelemetrySnapshot(
                hostId,
                at,
                List.of(
                        new ServiceStatus("demo-web", ActiveState.ACTIVE, "running", 0, at),
                        new ServiceStatus("racpr-mariadb", ActiveState.ACTIVE, "running", 0, at)),
                List.of(new HealthCheckResult("website", "http://localhost:8088/", 200, 10L, true, null, at)));
    }

    private void postSnapshot(TelemetrySnapshot snapshot) throws Exception {
        mockMvc.perform(post("/api/v1/telemetry")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(snapshot)))
                .andExpect(status().isAccepted());
        incidentExecutor.submit(() -> {}).get(5, TimeUnit.SECONDS);
    }
}
