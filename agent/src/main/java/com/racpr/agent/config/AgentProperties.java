package com.racpr.agent.config;

import com.racpr.agent.collect.HealthTarget;
import com.racpr.agent.collect.ServiceWhitelist;
import com.racpr.common.model.ActionType;
import jakarta.annotation.PostConstruct;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.io.File;
import java.nio.file.FileSystems;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

@ConfigurationProperties(prefix = "agent")
public class AgentProperties {

    private static final Set<String> FORBIDDEN_CLEAN_DIRECTORIES = Set.of(
            "/", "/etc", "/usr", "/bin", "/sbin", "/lib", "/lib64",
            "/boot", "/home", "/root", "/var", "/opt", "/dev", "/proc", "/sys");

    private String hostId;
    private String controllerUrl;
    private String token;
    private long collectIntervalSeconds;
    private long pollIntervalSeconds = 5;
    private Actions actions = new Actions();
    private Whitelist whitelist = new Whitelist();
    private List<HealthTargetConfig> healthTargets = new ArrayList<>();
    private Disk disk = new Disk();
    private Map<String, CleanPathConfig> cleanPaths = new LinkedHashMap<>();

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
        if (pollIntervalSeconds <= 0) {
            throw new IllegalStateException(
                    "agent.pollIntervalSeconds must be positive, got: " + pollIntervalSeconds);
        }
        if (whitelist == null || whitelist.getServices() == null || whitelist.getServices().isEmpty()) {
            throw new IllegalStateException("agent.whitelist.services must not be empty");
        }
        if (whitelist.getActions() == null || whitelist.getActions().isEmpty()) {
            throw new IllegalStateException("agent.whitelist.actions must not be empty");
        }
        // Validate service name format at startup as well.
        new ServiceWhitelist(whitelist.getServices());
        if (disk == null || disk.getPaths() == null) {
            throw new IllegalStateException("agent.disk.paths must not be null");
        }
        for (String path : disk.getPaths()) {
            if (path == null || path.isBlank()) {
                throw new IllegalStateException("agent.disk.paths must not contain blank entries");
            }
        }
        if (cleanPaths == null) {
            throw new IllegalStateException("agent.cleanPaths must not be null");
        }
        for (Map.Entry<String, CleanPathConfig> entry : cleanPaths.entrySet()) {
            validateCleanPath(entry.getKey(), entry.getValue());
        }
    }

    private void validateCleanPath(String service, CleanPathConfig config) {
        if (service == null || service.isBlank()) {
            throw new IllegalStateException("agent.cleanPaths service key must not be blank");
        }
        if (!whitelist.getServices().contains(service)) {
            throw new IllegalStateException(
                    "agent.cleanPaths." + service + ": service '" + service + "' must be in agent.whitelist.services");
        }
        if (config == null) {
            throw new IllegalStateException("agent.cleanPaths." + service + " must not be null");
        }
        String rawDir = config.getDirectory();
        if (rawDir == null || rawDir.isBlank()) {
            throw new IllegalStateException("agent.cleanPaths." + service + ".directory must not be blank");
        }
        Path parsed;
        try {
            parsed = Path.of(rawDir);
        } catch (InvalidPathException e) {
            throw new IllegalStateException(
                    "agent.cleanPaths." + service + ".directory is invalid: " + rawDir, e);
        }
        if (!parsed.isAbsolute()) {
            throw new IllegalStateException(
                    "agent.cleanPaths." + service + ".directory must be absolute: " + rawDir);
        }
        for (Path segment : parsed) {
            String part = segment.toString();
            if ("..".equals(part) || ".".equals(part)) {
                throw new IllegalStateException(
                        "agent.cleanPaths." + service + ".directory must be normalised without '.' or '..': " + rawDir);
            }
        }
        Path normalized = parsed.normalize();
        if (!normalized.equals(parsed)) {
            throw new IllegalStateException(
                    "agent.cleanPaths." + service + ".directory must already be normalised: " + rawDir);
        }
        String normalizedStr = normalized.toString();
        if (FORBIDDEN_CLEAN_DIRECTORIES.contains(normalizedStr)) {
            throw new IllegalStateException(
                    "agent.cleanPaths." + service + ".directory cannot be system root directory: " + normalizedStr);
        }
        if (normalized.getNameCount() < 2) {
            throw new IllegalStateException(
                    "agent.cleanPaths." + service + ".directory must have at least two path segments: " + rawDir);
        }
        String pattern = config.getPattern();
        if (pattern == null || pattern.isBlank()) {
            throw new IllegalStateException("agent.cleanPaths." + service + ".pattern must not be blank");
        }
        if (pattern.contains("/") || pattern.contains("\\") || pattern.contains(File.separator)) {
            throw new IllegalStateException(
                    "agent.cleanPaths." + service + ".pattern must not contain a path separator: " + pattern);
        }
        try {
            FileSystems.getDefault().getPathMatcher("glob:" + pattern);
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException(
                    "agent.cleanPaths." + service + ".pattern is not a valid glob: " + pattern, e);
        }
        if (config.getMinAgeMinutes() < 1) {
            throw new IllegalStateException(
                    "agent.cleanPaths." + service + ".minAgeMinutes must be >= 1, got: " + config.getMinAgeMinutes());
        }
        if (config.getMaxFiles() < 1) {
            throw new IllegalStateException(
                    "agent.cleanPaths." + service + ".maxFiles must be >= 1, got: " + config.getMaxFiles());
        }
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

    public String getToken() {
        return token;
    }

    public void setToken(String token) {
        this.token = token;
    }

    public long getCollectIntervalSeconds() {
        return collectIntervalSeconds;
    }

    public void setCollectIntervalSeconds(long collectIntervalSeconds) {
        this.collectIntervalSeconds = collectIntervalSeconds;
    }

    public long getPollIntervalSeconds() {
        return pollIntervalSeconds;
    }

    public void setPollIntervalSeconds(long pollIntervalSeconds) {
        this.pollIntervalSeconds = pollIntervalSeconds;
    }

    public Actions getActions() {
        return actions;
    }

    public void setActions(Actions actions) {
        this.actions = actions;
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

    public Disk getDisk() {
        return disk;
    }

    public void setDisk(Disk disk) {
        this.disk = disk;
    }

    public static class Disk {
        private List<String> paths = new ArrayList<>();

        public List<String> getPaths() {
            return paths;
        }

        public void setPaths(List<String> paths) {
            this.paths = paths;
        }
    }

    public Map<String, CleanPathConfig> getCleanPaths() {
        return cleanPaths;
    }

    public void setCleanPaths(Map<String, CleanPathConfig> cleanPaths) {
        this.cleanPaths = cleanPaths;
    }

    public Map<String, String> cleanPathDirectories() {
        Map<String, String> directories = new LinkedHashMap<>();
        if (cleanPaths != null) {
            for (Map.Entry<String, CleanPathConfig> entry : cleanPaths.entrySet()) {
                if (entry.getValue() != null && entry.getValue().getDirectory() != null) {
                    directories.put(entry.getKey(), entry.getValue().getDirectory());
                }
            }
        }
        return Map.copyOf(directories);
    }

    public static class CleanPathConfig {
        private String directory;
        private String pattern = "*.log";
        private int minAgeMinutes = 60;
        private int maxFiles = 500;

        public String getDirectory() {
            return directory;
        }

        public void setDirectory(String directory) {
            this.directory = directory;
        }

        public String getPattern() {
            return pattern;
        }

        public void setPattern(String pattern) {
            this.pattern = pattern;
        }

        public int getMinAgeMinutes() {
            return minAgeMinutes;
        }

        public void setMinAgeMinutes(int minAgeMinutes) {
            this.minAgeMinutes = minAgeMinutes;
        }

        public int getMaxFiles() {
            return maxFiles;
        }

        public void setMaxFiles(int maxFiles) {
            this.maxFiles = maxFiles;
        }
    }

    public static class Actions {
        private boolean dryRun = true;

        public boolean isDryRun() {
            return dryRun;
        }

        public void setDryRun(boolean dryRun) {
            this.dryRun = dryRun;
        }
    }

    public static class Whitelist {
        private List<String> services = new ArrayList<>();
        private List<ActionType> actions = new ArrayList<>();

        public List<String> getServices() {
            return services;
        }

        public void setServices(List<String> services) {
            this.services = services;
        }

        public List<ActionType> getActions() {
            return actions;
        }

        public void setActions(List<ActionType> actions) {
            this.actions = actions;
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

    @Override
    public String toString() {
        // Deliberately exclude token so secrets never leak into logs or diagnostics.
        return "AgentProperties{"
                + "hostId='" + hostId + '\''
                + ", controllerUrl='" + controllerUrl + '\''
                + ", collectIntervalSeconds=" + collectIntervalSeconds
                + ", pollIntervalSeconds=" + pollIntervalSeconds
                + ", tokenConfigured=" + (token != null && !token.isBlank())
                + '}';
    }
}
