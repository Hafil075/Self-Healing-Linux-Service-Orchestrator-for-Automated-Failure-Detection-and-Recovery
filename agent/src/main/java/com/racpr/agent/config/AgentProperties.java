package com.racpr.agent.config;

import com.racpr.agent.collect.HealthTarget;
import com.racpr.agent.collect.ServiceWhitelist;
import jakarta.annotation.PostConstruct;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.List;

@ConfigurationProperties(prefix = "agent")
public class AgentProperties {

    private String hostId;
    private String controllerUrl;
    private long collectIntervalSeconds;
    private Whitelist whitelist = new Whitelist();
    private List<HealthTargetConfig> healthTargets = new ArrayList<>();

    @PostConstruct
    public void validate() {
        if (hostId == null || hostId.isBlank()) {
            throw new IllegalStateException("agent.hostId must not be blank");
        }
        if (controllerUrl == null || controllerUrl.isBlank()) {
            throw new IllegalStateException("agent.controllerUrl must not be blank");
        }
        if (collectIntervalSeconds <= 0) {
            throw new IllegalStateException(
                    "agent.collectIntervalSeconds must be positive, got: " + collectIntervalSeconds);
        }
        if (whitelist == null || whitelist.getServices() == null || whitelist.getServices().isEmpty()) {
            throw new IllegalStateException("agent.whitelist.services must not be empty");
        }
        // Validate service name format at startup as well.
        new ServiceWhitelist(whitelist.getServices());
    }

    public String getHostId() {
        return hostId;
    }

    public void setHostId(String hostId) {
        this.hostId = hostId;
    }

    public String getControllerUrl() {
        return controllerUrl;
    }

    public void setControllerUrl(String controllerUrl) {
        this.controllerUrl = controllerUrl;
    }

    public long getCollectIntervalSeconds() {
        return collectIntervalSeconds;
    }

    public void setCollectIntervalSeconds(long collectIntervalSeconds) {
        this.collectIntervalSeconds = collectIntervalSeconds;
    }

    public Whitelist getWhitelist() {
        return whitelist;
    }

    public void setWhitelist(Whitelist whitelist) {
        this.whitelist = whitelist;
    }

    public List<HealthTargetConfig> getHealthTargets() {
        return healthTargets;
    }

    public void setHealthTargets(List<HealthTargetConfig> healthTargets) {
        this.healthTargets = healthTargets;
    }

    public List<HealthTarget> toHealthTargets() {
        if (healthTargets == null) {
            return List.of();
        }
        return healthTargets.stream()
                .map(HealthTargetConfig::toHealthTarget)
                .toList();
    }

    public static class Whitelist {
        private List<String> services = new ArrayList<>();

        public List<String> getServices() {
            return services;
        }

        public void setServices(List<String> services) {
            this.services = services;
        }
    }

    public static class HealthTargetConfig {
        private String name;
        private String url;
        private long timeoutMs = 2000;

        public String getName() {
            return name;
        }

        public void setName(String name) {
            this.name = name;
        }

        public String getUrl() {
            return url;
        }

        public void setUrl(String url) {
            this.url = url;
        }

        public long getTimeoutMs() {
            return timeoutMs;
        }

        public void setTimeoutMs(long timeoutMs) {
            this.timeoutMs = timeoutMs;
        }

        public HealthTarget toHealthTarget() {
            return new HealthTarget(name, url, timeoutMs);
        }
    }
}
