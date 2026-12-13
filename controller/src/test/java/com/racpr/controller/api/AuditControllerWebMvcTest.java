package com.racpr.controller.api;

import com.racpr.controller.audit.AuditEntry;
import com.racpr.controller.audit.AuditLog;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.List;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(AuditController.class)
class AuditControllerWebMvcTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private AuditLog auditLog;

    @Test
    void capsAuditLimitToMax1000AndDefaultsTo100() throws Exception {
        Instant now = Instant.parse("2026-12-13T12:00:00Z");
        when(auditLog.tail(100)).thenReturn(List.of(
                new AuditEntry(now, "inc-1", "vm-1", "APPROVAL_GRANTED", "ok", "admin")));
        when(auditLog.tail(1000)).thenReturn(List.of());

        mockMvc.perform(get("/api/v1/audit"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].actor").value("admin"))
                .andExpect(jsonPath("$[0].type").value("APPROVAL_GRANTED"));
        verify(auditLog).tail(100);

        mockMvc.perform(get("/api/v1/audit?limit=9999"))
                .andExpect(status().isOk());
        verify(auditLog).tail(1000);
    }
}
