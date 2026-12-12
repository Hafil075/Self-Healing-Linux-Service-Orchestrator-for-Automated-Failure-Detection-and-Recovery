package com.racpr.agent.config;

import com.racpr.common.model.ActionType;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

import static org.assertj.core.api.Assertions.assertThat;

class AgentPropertiesTests {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(TestConfig.class);

    @Test
    void bindsValidProperties() {
        contextRunner
                .withPropertyValues(
                        "agent.host-id=vm-1",
                        "agent.controller-url=http://localhost:8080",
                        "agent.collect-interval-seconds=15",
                        "agent.poll-interval-seconds=7",
                        "agent.actions.dry-run=false",
                        "agent.whitelist.services=apache2,mysql",
                        "agent.whitelist.actions=RESTART_SERVICE,START_SERVICE",
                        "agent.health-targets[0].name=website",
                        "agent.health-targets[0].url=http://localhost/",
                        "agent.health-targets[0].timeout-ms=1500")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    AgentProperties props = context.getBean(AgentProperties.class);
                    assertThat(props.getHostId()).isEqualTo("vm-1");
                    assertThat(props.getControllerUrl()).isEqualTo("http://localhost:8080");
                    assertThat(props.getCollectIntervalSeconds()).isEqualTo(15);
                    assertThat(props.getPollIntervalSeconds()).isEqualTo(7);
                    assertThat(props.getActions().isDryRun()).isFalse();
                    assertThat(props.getWhitelist().getServices()).containsExactly("apache2", "mysql");
                    assertThat(props.getWhitelist().getActions())
                            .containsExactly(ActionType.RESTART_SERVICE, ActionType.START_SERVICE);
                    assertThat(props.toHealthTargets()).hasSize(1);
                    assertThat(props.toHealthTargets().getFirst().name()).isEqualTo("website");
                    assertThat(props.toHealthTargets().getFirst().url()).isEqualTo("http://localhost/");
                    assertThat(props.toHealthTargets().getFirst().timeoutMs()).isEqualTo(1500L);
                });
    }

    @Test
    void failsWhenHostIdIsBlank() {
        contextRunner
                .withPropertyValues(
                        "agent.host-id=   ",
                        "agent.controller-url=http://localhost:8080",
                        "agent.collect-interval-seconds=10",
                        "agent.whitelist.services=mysql")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasRootCauseInstanceOf(IllegalStateException.class)
                            .rootCause()
                            .hasMessageContaining("hostId");
                });
    }

    @Test
    void failsWhenWhitelistIsEmpty() {
        contextRunner
                .withPropertyValues(
                        "agent.host-id=vm-1",
                        "agent.controller-url=http://localhost:8080",
                        "agent.collect-interval-seconds=10")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasRootCauseInstanceOf(IllegalStateException.class)
                            .rootCause()
                            .hasMessageContaining("whitelist");
                });
    }

    @Test
    void failsWhenCollectIntervalIsNonPositive() {
        contextRunner
                .withPropertyValues(
                        "agent.host-id=vm-1",
                        "agent.controller-url=http://localhost:8080",
                        "agent.collect-interval-seconds=0",
                        "agent.whitelist.services=mysql",
                        "agent.whitelist.actions=START_SERVICE")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasRootCauseInstanceOf(IllegalStateException.class)
                            .rootCause()
                            .hasMessageContaining("collectIntervalSeconds");
                });
    }

    @Test
    void failsWhenPollIntervalIsNonPositive() {
        contextRunner
                .withPropertyValues(
                        "agent.host-id=vm-1",
                        "agent.controller-url=http://localhost:8080",
                        "agent.collect-interval-seconds=10",
                        "agent.poll-interval-seconds=0",
                        "agent.whitelist.services=mysql",
                        "agent.whitelist.actions=START_SERVICE")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasRootCauseInstanceOf(IllegalStateException.class)
                            .rootCause()
                            .hasMessageContaining("pollIntervalSeconds");
                });
    }

    @Test
    void failsWhenActionWhitelistIsEmpty() {
        contextRunner
                .withPropertyValues(
                        "agent.host-id=vm-1",
                        "agent.controller-url=http://localhost:8080",
                        "agent.collect-interval-seconds=10",
                        "agent.whitelist.services=mysql")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasRootCauseInstanceOf(IllegalStateException.class)
                            .rootCause()
                            .hasMessageContaining("whitelist.actions");
                });
    }

    @Test
    void bindsAndValidatesDiskPaths() {
        contextRunner
                .withPropertyValues(
                        "agent.host-id=vm-1",
                        "agent.controller-url=http://localhost:8080",
                        "agent.collect-interval-seconds=10",
                        "agent.whitelist.services=mysql",
                        "agent.whitelist.actions=START_SERVICE",
                        "agent.disk.paths=/,/var/lib")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    AgentProperties props = context.getBean(AgentProperties.class);
                    assertThat(props.getDisk().getPaths()).containsExactly("/", "/var/lib");
                });

        contextRunner
                .withPropertyValues(
                        "agent.host-id=vm-1",
                        "agent.controller-url=http://localhost:8080",
                        "agent.collect-interval-seconds=10",
                        "agent.whitelist.services=mysql",
                        "agent.whitelist.actions=START_SERVICE",
                        "agent.disk.paths[0]=   ")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasRootCauseInstanceOf(IllegalStateException.class)
                            .rootCause()
                            .hasMessageContaining("disk.paths");
                });
    }

    @Configuration
    @EnableConfigurationProperties(AgentProperties.class)
    static class TestConfig {
    }
}
