package com.racpr.agent.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.racpr.agent.action.ActionExecutor;
import com.racpr.agent.action.ActionPoller;
import com.racpr.agent.action.ActionWhitelist;
import com.racpr.agent.action.WhitelistedActionExecutor;
import com.racpr.agent.collect.HealthChecker;
import com.racpr.agent.collect.HttpHealthChecker;
import com.racpr.agent.collect.ServiceStateCollector;
import com.racpr.agent.collect.ServiceWhitelist;
import com.racpr.agent.collect.SystemdStateCollector;
import com.racpr.agent.os.CommandRunner;
import com.racpr.agent.os.ProcessCommandRunner;
import com.racpr.agent.report.RestTelemetrySender;
import com.racpr.agent.report.TelemetryBuffer;
import com.racpr.agent.report.TelemetrySender;
import com.racpr.agent.scheduler.CollectionCycle;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

import java.time.Clock;

@Configuration
@EnableConfigurationProperties(AgentProperties.class)
public class AgentConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    @ConditionalOnMissingBean
    public CommandRunner commandRunner() {
        return new ProcessCommandRunner();
    }

    @Bean
    public ServiceWhitelist serviceWhitelist(AgentProperties properties) {
        return new ServiceWhitelist(properties.getWhitelist().getServices());
    }

    @Bean
    public ServiceStateCollector serviceStateCollector(
            CommandRunner commandRunner,
            ServiceWhitelist serviceWhitelist,
            Clock clock) {
        return new SystemdStateCollector(commandRunner, serviceWhitelist, clock);
    }

    @Bean
    public HealthChecker healthChecker(Clock clock) {
        return new HttpHealthChecker(clock);
    }

    @Bean
    public TelemetryBuffer telemetryBuffer() {
        return new TelemetryBuffer();
    }

    @Bean
    public TelemetrySender telemetrySender(
            RestClient.Builder restClientBuilder,
            AgentProperties properties,
            ObjectMapper objectMapper) {
        return new RestTelemetrySender(restClientBuilder, properties.getControllerUrl(), objectMapper);
    }

    @Bean
    public CollectionCycle collectionCycle(
            AgentProperties properties,
            ServiceStateCollector serviceStateCollector,
            HealthChecker healthChecker,
            TelemetrySender telemetrySender,
            TelemetryBuffer telemetryBuffer,
            Clock clock) {
        return new CollectionCycle(
                properties.getHostId(),
                properties.getWhitelist().getServices(),
                properties.toHealthTargets(),
                serviceStateCollector,
                healthChecker,
                telemetrySender,
                telemetryBuffer,
                clock);
    }

    @Bean
    public ActionWhitelist actionWhitelist(AgentProperties properties) {
        return new ActionWhitelist(properties.getWhitelist().getActions());
    }

    @Bean
    public ActionExecutor actionExecutor(
            AgentProperties properties,
            ServiceWhitelist serviceWhitelist,
            ActionWhitelist actionWhitelist,
            CommandRunner commandRunner,
            HealthChecker healthChecker,
            Clock clock) {
        return new WhitelistedActionExecutor(
                properties.getHostId(),
                serviceWhitelist,
                actionWhitelist,
                commandRunner,
                healthChecker,
                properties.toHealthTargets(),
                clock,
                properties.getActions().isDryRun(),
                WhitelistedActionExecutor.DEFAULT_MAX_RECENT_ACTIONS);
    }

    @Bean
    public ActionPoller actionPoller(
            RestClient.Builder restClientBuilder,
            AgentProperties properties,
            ActionExecutor actionExecutor,
            ObjectMapper objectMapper) {
        return new ActionPoller(
                restClientBuilder,
                properties.getControllerUrl(),
                properties.getHostId(),
                actionExecutor,
                objectMapper);
    }
}
