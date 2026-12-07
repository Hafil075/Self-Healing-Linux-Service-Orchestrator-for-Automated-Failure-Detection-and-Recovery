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
import com.racpr.controller.recovery.QueuedActionStatus;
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

@SpringBootTest
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class Phase1EndToEndTest {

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
    void phase1SnapshotQueuesStartMysqlRefusesApacheRestartWithReasonAndRecordsResult() throws Exception {
        Instant now = Instant.now();
        TelemetrySnapshot phase1 = phase1Snapshot("vm-e2e-1", now);

        mockMvc.perform(post("/api/v1/telemetry")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(phase1)))
                .andExpect(status().isAccepted());

        drainAsyncIncidentWorker();

        List<QueuedAction> queued = actionQueue.findByHost("vm-e2e-1");
        assertEquals(1, queued.size());
        ActionCommand command = queued.getFirst().command();
        assertEquals(ActionType.START_SERVICE, command.type());
        assertEquals("mysql", command.targetService());
        assertTrue(queued.stream().noneMatch(q ->
                q.command().type() == ActionType.RESTART_SERVICE
                        && "apache2".equals(q.command().targetService())));

        // Repeated snapshot while action is pending must NOT enqueue a second action.
        mockMvc.perform(post("/api/v1/telemetry")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(phase1Snapshot("vm-e2e-1", now.plusSeconds(5)))))
                .andExpect(status().isAccepted());
        drainAsyncIncidentWorker();
        assertEquals(1, actionQueue.findByHost("vm-e2e-1").size());

        // Inspect incident via store & HTTP GET endpoint.
        Incident incident = incidentStore.findByHost("vm-e2e-1").getFirst();
        assertEquals(IncidentStatus.ACTION_APPROVED, incident.status());
        assertEquals("mysql", incident.rootCause());
        assertTrue(incident.events().stream().anyMatch(e ->
                "GATE_EVALUATED".equals(e.type())
                        && e.detail().contains("RESTART_SERVICE(apache2)")
                        && e.detail().contains("PreconditionGate")
                        && e.detail().contains("passed=false")
                        && e.detail().contains("mysql")));

        mockMvc.perform(get("/api/v1/incidents/" + incident.id()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTION_APPROVED"))
                .andExpect(jsonPath("$.rootCause").value("mysql"));

        // Agent polls pending actions once, then receives empty list on subsequent poll.
        mockMvc.perform(get("/api/v1/agents/vm-e2e-1/actions/pending"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].actionId").value(command.actionId()))
                .andExpect(jsonPath("$[0].type").value("START_SERVICE"))
                .andExpect(jsonPath("$[0].targetService").value("mysql"));

        mockMvc.perform(get("/api/v1/agents/vm-e2e-1/actions/pending"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isEmpty());

        // Agent submits ActionResult and controller stores it.
        ActionResult result = new ActionResult(
                command.actionId(), true, "systemctl start mysql succeeded", 240L, Instant.now());
        mockMvc.perform(post("/api/v1/actions/" + command.actionId() + "/result")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(result)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMPLETED"));

        QueuedAction completed = actionQueue.findByActionId(command.actionId()).orElseThrow();
        assertEquals(QueuedActionStatus.COMPLETED, completed.status());
        assertEquals(result, completed.result());

        Incident afterResult = incidentStore.findById(incident.id()).orElseThrow();
        assertEquals(IncidentStatus.VERIFYING, afterResult.status());
        assertTrue(afterResult.events().stream().anyMatch(e -> "ACTION_RESULT".equals(e.type())));
        assertTrue(afterResult.events().stream().anyMatch(e -> "ACTION_EXECUTED".equals(e.type())));
    }

    @Test
    void escalatesWhenNoCandidatePassesGatesAndQueuesNothing() throws Exception {
        Instant now = Instant.now();
        // apache2 FAILED with mysql ACTIVE -> candidates [START_SERVICE(apache2)? wait: test restart-only or app-fault]
        // Healthy services + unhealthy website -> null root cause -> no safe candidates -> ESCALATED.
        TelemetrySnapshot appFault = new TelemetrySnapshot(
                "vm-esc-1",
                now,
                List.of(
                        new ServiceStatus("apache2", ActiveState.ACTIVE, "running", 0, now),
                        new ServiceStatus("mysql", ActiveState.ACTIVE, "running", 0, now)),
                List.of(new HealthCheckResult(
                        "website", "http://localhost/health", 500, 15L, false, "HTTP 500", now)));

        mockMvc.perform(post("/api/v1/telemetry")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(appFault)))
                .andExpect(status().isAccepted());
        drainAsyncIncidentWorker();

        assertTrue(actionQueue.findByHost("vm-esc-1").isEmpty());
        Incident incident = incidentStore.findByHost("vm-esc-1").getFirst();
        assertEquals(IncidentStatus.ESCALATED, incident.status());
        assertTrue(incident.events().stream().anyMatch(e -> "INCIDENT_ESCALATED".equals(e.type())));
    }

    @Test
    void rateLimitBlocksFourthActionWithinWindowAndEscalates() throws Exception {
        Instant base = Instant.now();

        for (int i = 1; i <= 3; i++) {
            Instant cycleStart = base.plusSeconds((long) i * 40);
            mockMvc.perform(post("/api/v1/telemetry")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(
                                    phase1Snapshot("vm-rl-1", cycleStart))))
                    .andExpect(status().isAccepted());
            drainAsyncIncidentWorker();

            List<QueuedAction> allForHost = actionQueue.findByHost("vm-rl-1");
            assertEquals(i, allForHost.size());
            ActionCommand cmd = allForHost.getLast().command();

            mockMvc.perform(get("/api/v1/agents/vm-rl-1/actions/pending"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.length()").value(1));

            ActionResult res = new ActionResult(cmd.actionId(), true, "started", 100L, cycleStart);
            mockMvc.perform(post("/api/v1/actions/" + cmd.actionId() + "/result")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(res)))
                    .andExpect(status().isOk());

            // Verify recovery across the 30s observation window so the incident resolves cleanly.
            mockMvc.perform(post("/api/v1/telemetry")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(
                                    healthySnapshot("vm-rl-1", cycleStart.plusSeconds(1)))))
                    .andExpect(status().isAccepted());
            drainAsyncIncidentWorker();

            mockMvc.perform(post("/api/v1/telemetry")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(
                                    healthySnapshot("vm-rl-1", cycleStart.plusSeconds(31)))))
                    .andExpect(status().isAccepted());
            drainAsyncIncidentWorker();
        }

        // 4th failure within the 10-minute window must be blocked by RateLimitGate and escalated.
        mockMvc.perform(post("/api/v1/telemetry")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                phase1Snapshot("vm-rl-1", base.plusSeconds(200)))))
                .andExpect(status().isAccepted());
        drainAsyncIncidentWorker();

        assertEquals(3, actionQueue.findByHost("vm-rl-1").size());
        Incident incident = incidentStore.findByHost("vm-rl-1").getFirst();
        assertEquals(IncidentStatus.ESCALATED, incident.status());
        assertTrue(incident.events().stream().anyMatch(e ->
                "GATE_EVALUATED".equals(e.type())
                        && e.detail().contains("RateLimitGate")
                        && e.detail().contains("passed=false")));
    }

    private void drainAsyncIncidentWorker() throws Exception {
        incidentExecutor.submit(() -> {}).get(5, TimeUnit.SECONDS);
    }

    private static TelemetrySnapshot phase1Snapshot(String hostId, Instant at) {
        return new TelemetrySnapshot(
                hostId,
                at,
                List.of(
                        new ServiceStatus("apache2", ActiveState.ACTIVE, "running", 0, at),
                        new ServiceStatus("mysql", ActiveState.INACTIVE, "dead", 0, at)),
                List.of(new HealthCheckResult(
                        "website", "http://localhost/health", 500, 30L, false, "HTTP 500", at)));
    }

    private static TelemetrySnapshot healthySnapshot(String hostId, Instant at) {
        return new TelemetrySnapshot(
                hostId,
                at,
                List.of(
                        new ServiceStatus("apache2", ActiveState.ACTIVE, "running", 0, at),
                        new ServiceStatus("mysql", ActiveState.ACTIVE, "running", 0, at)),
                List.of(new HealthCheckResult(
                        "website", "http://localhost/health", 200, 10L, true, null, at)));
    }
}
