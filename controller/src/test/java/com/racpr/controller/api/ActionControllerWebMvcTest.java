package com.racpr.controller.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.racpr.common.model.ActionCommand;
import com.racpr.common.model.ActionResult;
import com.racpr.common.model.ActionType;
import com.racpr.controller.incident.IncidentService;
import com.racpr.controller.recovery.ActionQueue;
import com.racpr.controller.recovery.QueuedAction;
import com.racpr.controller.recovery.QueuedActionStatus;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(ActionController.class)
class ActionControllerWebMvcTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @MockitoBean
    private ActionQueue actionQueue;

    @MockitoBean
    private IncidentService incidentService;

    @Test
    void returnsPendingActionsOnceAndHandlesActionResultStatuses() throws Exception {
        Instant now = Instant.parse("2026-12-07T01:20:00Z");
        ActionCommand cmd = new ActionCommand(
                "act-1", "vm-1", ActionType.START_SERVICE, "mysql", Duration.ofSeconds(30));

        when(actionQueue.dispatchPendingForHost("vm-1"))
                .thenReturn(List.of(cmd))
                .thenReturn(List.of());

        mockMvc.perform(get("/api/v1/agents/vm-1/actions/pending"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].actionId").value("act-1"))
                .andExpect(jsonPath("$[0].type").value("START_SERVICE"))
                .andExpect(jsonPath("$[0].targetService").value("mysql"));

        mockMvc.perform(get("/api/v1/agents/vm-1/actions/pending"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isEmpty());

        ActionResult validResult = new ActionResult("act-1", true, "started mysql", 150L, now);
        QueuedAction completed = new QueuedAction(
                cmd, QueuedActionStatus.COMPLETED, "inc-1", validResult, now.minusSeconds(5), now.minusSeconds(2), now);
        when(actionQueue.recordResult(validResult)).thenReturn(Optional.of(completed));

        mockMvc.perform(post("/api/v1/actions/act-1/result")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(validResult)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.result.success").value(true));

        verify(incidentService).recordActionResult(completed);

        ActionResult unknownResult = new ActionResult("missing-act", true, "ok", 50L, now);
        when(actionQueue.recordResult(unknownResult)).thenReturn(Optional.empty());
        mockMvc.perform(post("/api/v1/actions/missing-act/result")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(unknownResult)))
                .andExpect(status().isNotFound());

        // Mismatched path vs body actionId -> 400
        mockMvc.perform(post("/api/v1/actions/other-id/result")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(validResult)))
                .andExpect(status().isBadRequest());

        // Invalid durationMs / malformed JSON -> 400
        mockMvc.perform(post("/api/v1/actions/act-1/result")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"actionId":"act-1","success":true,"summary":"x","durationMs":-5,"finishedAt":"2026-12-07T01:20:00Z"}
                                """))
                .andExpect(status().isBadRequest());
    }
}
