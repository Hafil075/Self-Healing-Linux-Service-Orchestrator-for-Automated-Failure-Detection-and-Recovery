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

    @Test
    void bindsValidCleanPathsAndRejectsUnsafeDirectoriesPatternsServicesAndAges() {
        contextRunner
                .withPropertyValues(
                        "agent.host-id=vm-1",
                        "agent.controller-url=http://localhost:8080",
                        "agent.collect-interval-seconds=10",
                        "agent.whitelist.services=apache2,mysql",
                        "agent.whitelist.actions=START_SERVICE,CLEAN_PATH",
                        "agent.clean-paths.apache2.directory=/var/log/apache2")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    AgentProperties props = context.getBean(AgentProperties.class);
                    AgentProperties.CleanPathConfig cfg = props.getCleanPaths().get("apache2");
                    assertThat(cfg.getDirectory()).isEqualTo("/var/log/apache2");
                    assertThat(cfg.getPattern()).isEqualTo("*.log");
                    assertThat(cfg.getMinAgeMinutes()).isEqualTo(60);
                    assertThat(cfg.getMaxFiles()).isEqualTo(500);
                });

        for (String invalidDir : new String[]{"/", "/var", "var/log/apache2", "/var/log/../apache2", "/custom"}) {
            contextRunner
                    .withPropertyValues(
                            "agent.host-id=vm-1",
                            "agent.controller-url=http://localhost:8080",
                            "agent.collect-interval-seconds=10",
                            "agent.whitelist.services=apache2",
                            "agent.whitelist.actions=START_SERVICE",
                            "agent.clean-paths.apache2.directory=" + invalidDir)
                    .run(context -> {
                        assertThat(context).hasFailed();
                        assertThat(context.getStartupFailure())
                                .hasRootCauseInstanceOf(IllegalStateException.class)
                                .rootCause()
                                .hasMessageContaining("apache2");
                    });
        }

        // Pattern containing '/'
        contextRunner
                .withPropertyValues(
                        "agent.host-id=vm-1",
                        "agent.controller-url=http://localhost:8080",
                        "agent.collect-interval-seconds=10",
                        "agent.whitelist.services=apache2",
                        "agent.whitelist.actions=START_SERVICE",
                        "agent.clean-paths.apache2.directory=/var/log/apache2",
                        "agent.clean-paths.apache2.pattern=sub/*.log")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasRootCauseInstanceOf(IllegalStateException.class)
                            .rootCause()
                            .hasMessageContaining("apache2")
                            .hasMessageContaining("separator");
                });

        // Service not on whitelist
        contextRunner
                .withPropertyValues(
                        "agent.host-id=vm-1",
                        "agent.controller-url=http://localhost:8080",
                        "agent.collect-interval-seconds=10",
                        "agent.whitelist.services=apache2",
                        "agent.whitelist.actions=START_SERVICE",
                        "agent.clean-paths.nginx.directory=/var/log/nginx")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasRootCauseInstanceOf(IllegalStateException.class)
                            .rootCause()
                            .hasMessageContaining("nginx")
                            .hasMessageContaining("whitelist");
                });

        // min-age-minutes 0
        contextRunner
                .withPropertyValues(
                        "agent.host-id=vm-1",
                        "agent.controller-url=http://localhost:8080",
                        "agent.collect-interval-seconds=10",
                        "agent.whitelist.services=apache2",
                        "agent.whitelist.actions=START_SERVICE",
                        "agent.clean-paths.apache2.directory=/var/log/apache2",
                        "agent.clean-paths.apache2.min-age-minutes=0")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasRootCauseInstanceOf(IllegalStateException.class)
                            .rootCause()
                            .hasMessageContaining("apache2")
                            .hasMessageContaining("minAgeMinutes");
                });
    }

    @Test
    void bindsOptionalTokenAndExcludesSecretFromToString() {
        contextRunner
                .withPropertyValues(
                        "agent.host-id=vm-1",
                        "agent.controller-url=http://localhost:8080",
                        "agent.token=super-secret-agent-token",
                        "agent.collect-interval-seconds=10",
                        "agent.whitelist.services=mysql",
                        "agent.whitelist.actions=START_SERVICE")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    AgentProperties props = context.getBean(AgentProperties.class);
                    assertThat(props.getToken()).isEqualTo("super-secret-agent-token");
                    assertThat(props.toString()).doesNotContain("super-secret-agent-token");
                });

        contextRunner
                .withPropertyValues(
                        "agent.host-id=vm-1",
                        "agent.controller-url=http://localhost:8080",
                        "agent.token=   ",
                        "agent.collect-interval-seconds=10",
                        "agent.whitelist.services=mysql",
                        "agent.whitelist.actions=START_SERVICE")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    AgentProperties props = context.getBean(AgentProperties.class);
                    assertThat(props.getToken()).isBlank();
                });
    }

    @Configuration
    @EnableConfigurationProperties(AgentProperties.class)
    static class TestConfig {
    }
}
