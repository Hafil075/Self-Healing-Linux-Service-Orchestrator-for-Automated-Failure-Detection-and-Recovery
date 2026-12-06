package com.racpr.controller.api;

import com.racpr.controller.diagnosis.Confidence;
import com.racpr.controller.incident.Incident;
import com.racpr.controller.incident.IncidentEvent;
import com.racpr.controller.incident.IncidentService;
import com.racpr.controller.incident.IncidentStatus;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(IncidentController.class)
class IncidentControllerWebMvcTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private IncidentService incidentService;

    @Test
    void listsIncidentsAndGetsKnownIncidentById() throws Exception {
        Instant now = Instant.parse("2026-12-07T01:00:00Z");
        Incident incident = new Incident(
                "inc-123",
                "vm-1",
                IncidentStatus.DIAGNOSED,
                "mysql",
                Confidence.HIGH,
                List.of(new IncidentEvent(1L, "INCIDENT_OPENED", "Opened incident", now)),
                now,
                null);

        when(incidentService.listIncidents()).thenReturn(List.of(incident));
        when(incidentService.getIncident("inc-123")).thenReturn(Optional.of(incident));
        when(incidentService.getIncident("unknown-id")).thenReturn(Optional.empty());

        mockMvc.perform(get("/api/v1/incidents"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value("inc-123"))
                .andExpect(jsonPath("$[0].hostId").value("vm-1"))
                .andExpect(jsonPath("$[0].status").value("DIAGNOSED"))
                .andExpect(jsonPath("$[0].rootCause").value("mysql"));

        mockMvc.perform(get("/api/v1/incidents/inc-123"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value("inc-123"))
                .andExpect(jsonPath("$.events[0].type").value("INCIDENT_OPENED"));

        mockMvc.perform(get("/api/v1/incidents/unknown-id"))
                .andExpect(status().isNotFound());
    }
}
