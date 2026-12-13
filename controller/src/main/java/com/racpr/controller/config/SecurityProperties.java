package com.racpr.controller.config;

import jakarta.annotation.PostConstruct;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Token authentication settings for agent and administrator endpoints.
 */
@ConfigurationProperties(prefix = "racpr.security")
public class SecurityProperties {

    private boolean enabled = false;
    private String agentToken = "";
    private String adminToken = "";

    @PostConstruct
    public void validate() {
        if (!enabled) {
            return;
        }
        if (agentToken == null || agentToken.isBlank()) {
            throw new IllegalStateException(
                    "racpr.security.agent-token must not be blank when racpr.security.enabled=true");
        }
        if (adminToken == null || adminToken.isBlank()) {
            throw new IllegalStateException(
                    "racpr.security.admin-token must not be blank when racpr.security.enabled=true");
        }
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getAgentToken() {
        return agentToken;
    }

    public void setAgentToken(String agentToken) {
        this.agentToken = agentToken;
    }

    public String getAdminToken() {
        return adminToken;
    }

    public void setAdminToken(String adminToken) {
        this.adminToken = adminToken;
    }

    @Override
    public String toString() {
        // Deliberately exclude token secrets from string output.
        return "SecurityProperties{enabled=" + enabled + "}";
    }
}
