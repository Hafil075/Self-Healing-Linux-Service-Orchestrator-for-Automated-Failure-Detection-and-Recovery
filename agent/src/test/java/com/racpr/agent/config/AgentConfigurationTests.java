package com.racpr.agent.config;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class AgentConfigurationTests {

    @Test
    void returnsExpectedStartupMessageForDryRunMode() {
        assertEquals(
                "dry-run mode: no commands will be executed",
                AgentConfiguration.dryRunStartupMessage(true));
        assertEquals(
                "ACTION EXECUTION IS ENABLED (agent.actions.dryRun=false)",
                AgentConfiguration.dryRunStartupMessage(false));
    }
}
