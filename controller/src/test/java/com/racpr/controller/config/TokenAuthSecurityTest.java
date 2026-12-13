package com.racpr.controller.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.racpr.common.model.ActiveState;
import com.racpr.common.model.HealthCheckResult;
import com.racpr.common.model.ServiceStatus;
import com.racpr.common.model.TelemetrySnapshot;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.time.Instant;
import java.util.List;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "racpr.security.enabled=true",
        "racpr.security.agent-token=agent-secret-token",
        "racpr.security.admin-token=admin-secret-token",
        "racpr.approval.expiry-check-enabled=false",
        "racpr.audit.path="
})
@AutoConfigureMockMvc
class TokenAuthSecurityTest {

    private static final String AGENT_TOKEN = "agent-secret-token";
    private static final String ADMIN_TOKEN = "admin-secret-token";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void enforcesRoleSeparatedTokenAuthOnAllProtectedRoutesAndAllowsStaticRoot() throws Exception {
        TelemetrySnapshot healthy = new TelemetrySnapshot(
                "vm-auth-1",
                Instant.now(),
                List.of(
                        new ServiceStatus("apache2", ActiveState.ACTIVE, "running", 0, Instant.now()),
                        new ServiceStatus("mysql", ActiveState.ACTIVE, "running", 0, Instant.now())),
                List.of(new HealthCheckResult("website", "http://localhost/", 200, 5L, true, null, Instant.now())));
        String telemetryJson = objectMapper.writeValueAsString(healthy);
        String actionResultJson = "{\"actionId\":\"unknown\",\"success\":true,\"summary\":\"ok\",\"durationMs\":1,\"finishedAt\":\"2026-12-13T12:00:00Z\"}";

        // Agent routes reject missing, wrong, and admin tokens without leaking expected token role
        for (var builder : List.of(
                post("/api/v1/telemetry").contentType(MediaType.APPLICATION_JSON).content(telemetryJson),
                get("/api/v1/agents/vm-auth-1/actions/pending"),
                post("/api/v1/actions/unknown/result").contentType(MediaType.APPLICATION_JSON).content(actionResultJson))) {
            assertUnauthorizedWithoutRoleLeak(mockMvc.perform(builder).andExpect(status().isUnauthorized()).andReturn());
        }
        assertUnauthorizedWithoutRoleLeak(mockMvc.perform(post("/api/v1/telemetry")
                        .header("X-Agent-Token", "wrong-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(telemetryJson))
                .andExpect(status().isUnauthorized()).andReturn());
        assertUnauthorizedWithoutRoleLeak(mockMvc.perform(post("/api/v1/telemetry")
                        .header("X-Agent-Token", ADMIN_TOKEN)
                        .header("X-Admin-Token", ADMIN_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(telemetryJson))
                .andExpect(status().isUnauthorized()).andReturn());
        assertUnauthorizedWithoutRoleLeak(mockMvc.perform(get("/api/v1/agents/vm-auth-1/actions/pending")
                        .header("X-Admin-Token", ADMIN_TOKEN))
                .andExpect(status().isUnauthorized()).andReturn());

        // Agent routes accept valid X-Agent-Token
        mockMvc.perform(post("/api/v1/telemetry")
                        .header("X-Agent-Token", AGENT_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(telemetryJson))
                .andExpect(status().isAccepted());
        mockMvc.perform(get("/api/v1/agents/vm-auth-1/actions/pending")
                        .header("X-Agent-Token", AGENT_TOKEN))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/v1/actions/unknown/result")
                        .header("X-Agent-Token", AGENT_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(actionResultJson))
                .andExpect(status().isNotFound());

        // Admin routes reject missing, wrong, and agent tokens
        for (var builder : List.of(
                get("/api/v1/incidents"),
                get("/api/v1/incidents/inc-1"),
                post("/api/v1/incidents/inc-1/approve"),
                post("/api/v1/incidents/inc-1/reject"),
                get("/api/v1/audit"))) {
            assertUnauthorizedWithoutRoleLeak(mockMvc.perform(builder).andExpect(status().isUnauthorized()).andReturn());
        }
        assertUnauthorizedWithoutRoleLeak(mockMvc.perform(get("/api/v1/incidents")
                        .header("X-Admin-Token", AGENT_TOKEN)
                        .header("X-Agent-Token", AGENT_TOKEN))
                .andExpect(status().isUnauthorized()).andReturn());
        assertUnauthorizedWithoutRoleLeak(mockMvc.perform(get("/api/v1/audit")
                        .header("X-Admin-Token", "wrong"))
                .andExpect(status().isUnauthorized()).andReturn());

        // Admin routes accept valid X-Admin-Token
        mockMvc.perform(get("/api/v1/incidents").header("X-Admin-Token", ADMIN_TOKEN))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/incidents/inc-1").header("X-Admin-Token", ADMIN_TOKEN))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/v1/incidents/inc-1/approve").header("X-Admin-Token", ADMIN_TOKEN))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/v1/incidents/inc-1/reject").header("X-Admin-Token", ADMIN_TOKEN))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/audit").header("X-Admin-Token", ADMIN_TOKEN))
                .andExpect(status().isOk());

        // Static root "/" needs no token (not 401)
        int rootStatus = mockMvc.perform(get("/")).andReturn().getResponse().getStatus();
        assertNotEquals(401, rootStatus);
    }

    @Test
    void enabledSecurityWithBlankTokensFailsStartupNamingProperty() {
        ApplicationContextRunner runner = new ApplicationContextRunner()
                .withUserConfiguration(SecurityConfig.class);

        runner.withPropertyValues(
                        "racpr.security.enabled=true",
                        "racpr.security.agent-token=",
                        "racpr.security.admin-token=admin-tok")
                .run(ctx -> {
                    assertThat(ctx).hasFailed();
                    assertThat(ctx.getStartupFailure())
                            .rootCause()
                            .hasMessageContaining("racpr.security.agent-token");
                });

        runner.withPropertyValues(
                        "racpr.security.enabled=true",
                        "racpr.security.agent-token=agent-tok",
                        "racpr.security.admin-token=   ")
                .run(ctx -> {
                    assertThat(ctx).hasFailed();
                    assertThat(ctx.getStartupFailure())
                            .rootCause()
                            .hasMessageContaining("racpr.security.admin-token");
                });
    }

    private static void assertUnauthorizedWithoutRoleLeak(MvcResult result) throws Exception {
        String body = result.getResponse().getContentAsString().toLowerCase(Locale.ROOT);
        assertFalse(body.contains("agent"), "401 response must not mention agent: " + body);
        assertFalse(body.contains("admin"), "401 response must not mention admin: " + body);
        assertFalse(body.contains("x-agent-token"), "401 response must not mention token header: " + body);
        assertFalse(body.contains("x-admin-token"), "401 response must not mention token header: " + body);
    }
}
