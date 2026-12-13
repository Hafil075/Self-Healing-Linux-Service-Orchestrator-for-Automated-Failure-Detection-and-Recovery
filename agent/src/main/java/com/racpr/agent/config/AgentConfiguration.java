package com.racpr.agent.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.racpr.agent.action.ActionExecutor;
import com.racpr.agent.action.ActionPoller;
import com.racpr.agent.action.ActionWhitelist;
import com.racpr.agent.action.FilesystemPathCleaner;
import com.racpr.agent.action.PathCleaner;
import com.racpr.agent.action.WhitelistedActionExecutor;
import com.racpr.agent.collect.DiskUsageCollector;
import com.racpr.agent.collect.FileStoreDiskUsageCollector;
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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

import java.time.Clock;

@Configuration
@EnableConfigurationProperties(AgentProperties.class)
public class AgentConfiguration {

    private static final Logger log = LoggerFactory.getLogger(AgentConfiguration.class);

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
        return new RestTelemetrySender(
                restClientBuilder,
                properties.getControllerUrl(),
                objectMapper,
                properties.getToken());
    }

    @Bean
    public DiskUsageCollector diskUsageCollector(AgentProperties properties) {
        return new FileStoreDiskUsageCollector(properties.getDisk().getPaths());
    }

    @Bean
    public CollectionCycle collectionCycle(
            AgentProperties properties,
            ServiceStateCollector serviceStateCollector,
            HealthChecker healthChecker,
            DiskUsageCollector diskUsageCollector,
            TelemetrySender telemetrySender,
            TelemetryBuffer telemetryBuffer,
            Clock clock) {
        return new CollectionCycle(
                properties.getHostId(),
                properties.getWhitelist().getServices(),
                properties.toHealthTargets(),
                serviceStateCollector,
                healthChecker,
                diskUsageCollector,
                telemetrySender,
                telemetryBuffer,
                clock);
    }

    @Bean
    public ActionWhitelist actionWhitelist(AgentProperties properties) {
        return new ActionWhitelist(properties.getWhitelist().getActions());
    }

    @Bean
    public PathCleaner pathCleaner(AgentProperties properties, Clock clock) {
        return new FilesystemPathCleaner(properties.getCleanPaths(), clock);
    }

    @Bean
    public ActionExecutor actionExecutor(
            AgentProperties properties,
            ServiceWhitelist serviceWhitelist,
            ActionWhitelist actionWhitelist,
            CommandRunner commandRunner,
            HealthChecker healthChecker,
            PathCleaner pathCleaner,
            Clock clock) {
        boolean dryRun = properties.getActions().isDryRun();
        String message = dryRunStartupMessage(dryRun);
        if (dryRun) {
            log.info(message);
        } else {
            log.warn(message);
        }
        return new WhitelistedActionExecutor(
                properties.getHostId(),
                serviceWhitelist,
                actionWhitelist,
                commandRunner,
                healthChecker,
                properties.toHealthTargets(),
                pathCleaner,
                properties.cleanPathDirectories(),
                clock,
                dryRun,
                WhitelistedActionExecutor.DEFAULT_MAX_RECENT_ACTIONS);
    }

    static String dryRunStartupMessage(boolean dryRun) {
        return dryRun
                ? "dry-run mode: no commands will be executed"
                : "ACTION EXECUTION IS ENABLED (agent.actions.dryRun=false)";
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
                objectMapper,
                properties.getToken());
    }
}
