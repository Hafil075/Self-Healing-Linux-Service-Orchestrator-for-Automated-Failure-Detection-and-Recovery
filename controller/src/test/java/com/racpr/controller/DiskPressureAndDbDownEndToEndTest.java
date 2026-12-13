package com.racpr.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.racpr.common.model.ActionCommand;
import com.racpr.common.model.ActionResult;
import com.racpr.common.model.ActionType;
import com.racpr.common.model.ActiveState;
import com.racpr.common.model.DiskUsage;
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
        "racpr.dependencies.path=dependencies-arch.yml",
        "policy.whitelist.services=demo-web,racpr-mariadb",
        "policy.auto-approve=START_SERVICE,CLEAN_PATH"
})
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class DiskPressureAndDbDownEndToEndTest {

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
    void diskPressureWithAutoApproveQueuesCleanPathVerifiesBelowThresholdAndResolves() throws Exception {
        Instant base = Instant.now();
        TelemetrySnapshot diskFull = new TelemetrySnapshot(
                "vm-disk-1",
                base,
                List.of(
                        new ServiceStatus("demo-web", ActiveState.ACTIVE, "running", 0, base),
                        new ServiceStatus("racpr-mariadb", ActiveState.ACTIVE, "running", 0, base)),
                List.of(new HealthCheckResult("website", "http://localhost:8088/", 200, 10L, true, null, base)),
                List.of(new DiskUsage("/var/lib/racpr-demo", 1000L, 950L)));

        postSnapshot(diskFull);

        List<QueuedAction> queued = actionQueue.findByHost("vm-disk-1");
        assertEquals(1, queued.size());
        ActionCommand cmd = queued.getFirst().command();
        assertEquals(ActionType.CLEAN_PATH, cmd.type());
        assertEquals("demo-web", cmd.targetService());

        mockMvc.perform(get("/api/v1/agents/vm-disk-1/actions/pending"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1));

        ActionResult result = new ActionResult(cmd.actionId(), true, "deleted 10 files", 55L, base);
        mockMvc.perform(post("/api/v1/actions/" + cmd.actionId() + "/result")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(result)))
                .andExpect(status().isOk());

        // Still >= threshold does NOT advance window
        postSnapshot(snapshotBelowOrAt("vm-disk-1", base.plusSeconds(5), true, 910L));
        Incident verifying = incidentStore.findByHost("vm-disk-1").getFirst();
        assertEquals(IncidentStatus.VERIFYING, verifying.status());

        // Below threshold continuously for the 30s window -> RESOLVED
        postSnapshot(snapshotBelowOrAt("vm-disk-1", base.plusSeconds(10), true, 400L));
        postSnapshot(snapshotBelowOrAt("vm-disk-1", base.plusSeconds(41), true, 350L));

        Incident resolved = incidentStore.findByHost("vm-disk-1").getFirst();
        assertEquals(IncidentStatus.RESOLVED, resolved.status());
        assertTrue(resolved.events().stream().anyMatch(e -> "VERIFICATION_PASSED".equals(e.type())));
    }

    @Test
    void diskFullAndWebUnhealthyQueuesCleanPathAndNeverRestart() throws Exception {
        Instant now = Instant.now();
        TelemetrySnapshot both = new TelemetrySnapshot(
                "vm-disk-web-1",
                now,
                List.of(
                        new ServiceStatus("demo-web", ActiveState.ACTIVE, "running", 0, now),
                        new ServiceStatus("racpr-mariadb", ActiveState.ACTIVE, "running", 0, now)),
                List.of(new HealthCheckResult("website", "http://localhost:8088/", 500, 15L, false, "HTTP 500", now)),
                List.of(new DiskUsage("/var/lib/racpr-demo", 1000L, 960L)));

        postSnapshot(both);

        List<QueuedAction> queued = actionQueue.findByHost("vm-disk-web-1");
        assertEquals(1, queued.size());
        assertEquals(ActionType.CLEAN_PATH, queued.getFirst().command().type());
        assertEquals("demo-web", queued.getFirst().command().targetService());
        assertTrue(queued.stream().noneMatch(q -> q.command().type() == ActionType.RESTART_SERVICE));

        Incident incident = incidentStore.findByHost("vm-disk-web-1").getFirst();
        assertTrue(incident.events().stream().anyMatch(e ->
                "DIAGNOSIS_RECORDED".equals(e.type()) && e.detail().contains("DISK_PRESSURE")));
    }

    @Test
    void databaseDownQueuesStartMariadbAndNoDemoWebRestart() throws Exception {
        Instant now = Instant.now();
        TelemetrySnapshot dbDown = new TelemetrySnapshot(
                "vm-db-1",
                now,
                List.of(
                        new ServiceStatus("demo-web", ActiveState.ACTIVE, "running", 0, now),
                        new ServiceStatus("racpr-mariadb", ActiveState.INACTIVE, "dead", 0, now)),
                List.of(new HealthCheckResult("website", "http://localhost:8088/", 500, 20L, false, "HTTP 500", now)));

        postSnapshot(dbDown);

        List<QueuedAction> queued = actionQueue.findByHost("vm-db-1");
        assertEquals(1, queued.size());
        assertEquals(ActionType.START_SERVICE, queued.getFirst().command().type());
        assertEquals("racpr-mariadb", queued.getFirst().command().targetService());
        assertTrue(queued.stream().noneMatch(q ->
                q.command().type() == ActionType.RESTART_SERVICE
                        && "demo-web".equals(q.command().targetService())));
    }

    private TelemetrySnapshot snapshotBelowOrAt(String hostId, Instant at, boolean webHealthy, long usedBytes) {
        return new TelemetrySnapshot(
                hostId,
                at,
                List.of(
                        new ServiceStatus("demo-web", ActiveState.ACTIVE, "running", 0, at),
                        new ServiceStatus("racpr-mariadb", ActiveState.ACTIVE, "running", 0, at)),
                List.of(new HealthCheckResult(
                        "website", "http://localhost:8088/", webHealthy ? 200 : 500, 10L, webHealthy, null, at)),
                List.of(new DiskUsage("/var/lib/racpr-demo", 1000L, usedBytes)));
    }

    private void postSnapshot(TelemetrySnapshot snapshot) throws Exception {
        mockMvc.perform(post("/api/v1/telemetry")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(snapshot)))
                .andExpect(status().isAccepted());
        incidentExecutor.submit(() -> {}).get(5, TimeUnit.SECONDS);
    }
}
