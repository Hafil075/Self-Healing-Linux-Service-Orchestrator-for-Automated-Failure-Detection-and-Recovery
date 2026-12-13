package com.racpr.controller.dependency;

import com.racpr.common.model.ActionType;
import org.springframework.stereotype.Component;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.error.YAMLException;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Loads and validates a {@link DependencyGraph} from YAML matching {@code docs/architecture.md} section 9.1.
 */
@Component
public class DependencyConfigLoader {

    private static final long DEFAULT_HEALTH_TIMEOUT_MS = 2000L;

    public DependencyGraph load(String yamlContent) {
        if (yamlContent == null) {
            throw new IllegalArgumentException("YAML content must not be null");
        }
        Object parsed;
        try {
            parsed = new Yaml().load(yamlContent);
        } catch (YAMLException e) {
            throw new IllegalArgumentException("Invalid dependency YAML: " + e.getMessage(), e);
        }
        return buildGraph(parsed);
    }

    public DependencyGraph load(InputStream inputStream) {
        if (inputStream == null) {
            throw new IllegalArgumentException("Input stream must not be null");
        }
        try {
            String content = new String(inputStream.readAllBytes(), StandardCharsets.UTF_8);
            return load(content);
        } catch (IOException e) {
            throw new IllegalArgumentException("Failed to read dependency YAML: " + e.getMessage(), e);
        }
    }

    public DependencyGraph loadFromClasspath(String resourcePath) {
        if (resourcePath == null || resourcePath.isBlank()) {
            throw new IllegalArgumentException("Resource path must not be blank");
        }
        String normalized = resourcePath.startsWith("/") ? resourcePath.substring(1) : resourcePath;
        try (InputStream in = getClass().getClassLoader().getResourceAsStream(normalized)) {
            if (in == null) {
                throw new IllegalArgumentException("Dependency configuration resource not found: " + resourcePath);
            }
            return load(in);
        } catch (IOException e) {
            throw new IllegalArgumentException("Failed to close resource stream for " + resourcePath, e);
        }
    }

    public DependencyGraph loadFromFile(Path filePath) {
        if (filePath == null) {
            throw new IllegalArgumentException("Dependency configuration file path must not be null");
        }
        if (!Files.exists(filePath) || !Files.isRegularFile(filePath)) {
            throw new IllegalArgumentException("Dependency configuration file not found: " + filePath);
        }
        try (InputStream in = Files.newInputStream(filePath)) {
            return load(in);
        } catch (IOException e) {
            throw new IllegalArgumentException(
                    "Failed to read dependency configuration file " + filePath + ": " + e.getMessage(), e);
        }
    }

    public DependencyGraph loadLocation(String location) {
        if (location == null || location.isBlank()) {
            throw new IllegalArgumentException("Dependency configuration path must not be blank");
        }
        if (location.startsWith("file:")) {
            String rawPath = location.substring("file:".length());
            if (rawPath.isBlank()) {
                throw new IllegalArgumentException("Dependency configuration file path must not be blank: " + location);
            }
            return loadFromFile(Path.of(rawPath));
        }
        return loadFromClasspath(location);
    }

    private DependencyGraph buildGraph(Object parsed) {
        if (parsed == null) {
            return DependencyGraph.empty();
        }
        if (!(parsed instanceof Map<?, ?> root)) {
            throw new IllegalArgumentException("Dependency configuration root must be a YAML mapping");
        }
        if (root.isEmpty()) {
            return DependencyGraph.empty();
        }

        Map<String, ServiceDefinition> services = parseServices(root.get("services"));
        Map<String, HealthTargetDefinition> healthTargets = parseHealthTargets(root.get("healthTargets"));
        return DependencyGraph.of(services, healthTargets);
    }

    private Map<String, ServiceDefinition> parseServices(Object rawServices) {
        if (rawServices == null) {
            return Map.of();
        }
        if (!(rawServices instanceof Map<?, ?> serviceEntries)) {
            throw new IllegalArgumentException("'services' must be a YAML mapping");
        }
        Map<String, ServiceDefinition> result = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : serviceEntries.entrySet()) {
            String serviceName = requireNonBlankString(entry.getKey(), "Service name must be a non-blank string");
            Object rawBody = entry.getValue();
            if (rawBody == null) {
                result.put(serviceName, new ServiceDefinition(serviceName, List.of(), ServiceImportance.MEDIUM, null));
                continue;
            }
            if (!(rawBody instanceof Map<?, ?> body)) {
                throw new IllegalArgumentException(
                        "Configuration for service '" + serviceName + "' must be a YAML mapping");
            }
            List<String> dependsOn = parseDependsOn(serviceName, body.get("dependsOn"));
            ServiceImportance importance = parseImportance(serviceName, body.get("importance"));
            String healthTarget = parseHealthTarget(serviceName, body.get("healthTarget"));
            String unit = parseUnit(serviceName, body.get("unit"));
            List<ActionType> allowedActions = parseAllowedActions(serviceName, body.get("allowedActions"));
            RestartMode restart = parseRestartMode(serviceName, body.get("restart"));
            String diskMount = parseDiskMount(serviceName, body.get("diskMount"));
            Integer diskThresholdPercent = parseDiskThresholdPercent(serviceName, body.get("diskThresholdPercent"));
            result.put(serviceName, new ServiceDefinition(
                    serviceName,
                    dependsOn,
                    importance,
                    healthTarget,
                    unit,
                    allowedActions,
                    restart,
                    diskMount,
                    diskThresholdPercent));
        }
        return result;
    }

    private List<String> parseDependsOn(String serviceName, Object rawDependsOn) {
        if (rawDependsOn == null) {
            return List.of();
        }
        if (!(rawDependsOn instanceof List<?> rawList)) {
            throw new IllegalArgumentException(
                    "'dependsOn' for service '" + serviceName + "' must be a list");
        }
        List<String> dependencies = new ArrayList<>(rawList.size());
        for (Object item : rawList) {
            String depName = requireNonBlankString(
                    item,
                    "'dependsOn' for service '" + serviceName + "' must contain non-blank service names");
            dependencies.add(depName);
        }
        return dependencies;
    }

    private ServiceImportance parseImportance(String serviceName, Object rawImportance) {
        if (rawImportance == null) {
            return ServiceImportance.MEDIUM;
        }
        String value = requireNonBlankString(
                rawImportance,
                "'importance' for service '" + serviceName + "' must be a non-blank string");
        try {
            return ServiceImportance.valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(
                    "Invalid importance '" + value + "' for service '" + serviceName
                            + "'. Expected one of: LOW, MEDIUM, HIGH, CRITICAL");
        }
    }

    private String parseHealthTarget(String serviceName, Object rawHealthTarget) {
        if (rawHealthTarget == null) {
            return null;
        }
        return requireNonBlankString(
                rawHealthTarget,
                "'healthTarget' for service '" + serviceName + "' must be a non-blank string");
    }

    private String parseUnit(String serviceName, Object rawUnit) {
        if (rawUnit == null) {
            return serviceName + ".service";
        }
        return requireNonBlankString(
                rawUnit,
                "'unit' for service '" + serviceName + "' must be a non-blank string");
    }

    private List<ActionType> parseAllowedActions(String serviceName, Object rawAllowedActions) {
        if (rawAllowedActions == null) {
            return null;
        }
        if (!(rawAllowedActions instanceof List<?> rawList)) {
            throw new IllegalArgumentException(
                    "'allowedActions' for service '" + serviceName + "' must be a list");
        }
        List<ActionType> actions = new ArrayList<>(rawList.size());
        for (Object item : rawList) {
            String actionName = requireNonBlankString(
                    item,
                    "'allowedActions' for service '" + serviceName + "' must contain non-blank action names");
            try {
                actions.add(ActionType.valueOf(actionName.toUpperCase(Locale.ROOT)));
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException(
                        "Unknown action '" + actionName + "' in 'allowedActions' for service '" + serviceName + "'");
            }
        }
        return actions;
    }

    private RestartMode parseRestartMode(String serviceName, Object rawRestart) {
        if (rawRestart == null) {
            return RestartMode.APPROVAL;
        }
        String value = requireNonBlankString(
                rawRestart,
                "'restart' for service '" + serviceName + "' must be a non-blank string");
        try {
            return RestartMode.valueOf(value.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(
                    "Invalid restart value '" + value + "' for service '" + serviceName
                            + "'. Expected one of: auto, approval, never");
        }
    }

    private String parseDiskMount(String serviceName, Object rawDiskMount) {
        if (rawDiskMount == null) {
            return null;
        }
        return requireNonBlankString(
                rawDiskMount,
                "'diskMount' for service '" + serviceName + "' must be a non-blank string");
    }

    private Integer parseDiskThresholdPercent(String serviceName, Object rawThreshold) {
        if (rawThreshold == null) {
            return null;
        }
        if (rawThreshold instanceof Number num) {
            double asDouble = num.doubleValue();
            int value = num.intValue();
            if (asDouble != value) {
                throw new IllegalArgumentException(
                        "'diskThresholdPercent' for service '" + serviceName + "' must be an integer");
            }
            if (value < 1 || value > 100) {
                throw new IllegalArgumentException(
                        "'diskThresholdPercent' for service '" + serviceName
                                + "' must be between 1 and 100, got: " + value);
            }
            return value;
        }
        throw new IllegalArgumentException(
                "'diskThresholdPercent' for service '" + serviceName + "' must be a number");
    }

    private Map<String, HealthTargetDefinition> parseHealthTargets(Object rawHealthTargets) {
        if (rawHealthTargets == null) {
            return Map.of();
        }
        if (!(rawHealthTargets instanceof Map<?, ?> targetEntries)) {
            throw new IllegalArgumentException("'healthTargets' must be a YAML mapping");
        }
        Map<String, HealthTargetDefinition> result = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : targetEntries.entrySet()) {
            String targetName = requireNonBlankString(
                    entry.getKey(),
                    "Health target name must be a non-blank string");
            if (!(entry.getValue() instanceof Map<?, ?> body)) {
                throw new IllegalArgumentException(
                        "Configuration for health target '" + targetName + "' must be a YAML mapping");
            }
            String url = requireNonBlankString(
                    body.get("url"),
                    "'url' for health target '" + targetName + "' must be a non-blank string");
            long timeoutMs = parseTimeoutMs(targetName, body.get("timeoutMs"));
            result.put(targetName, new HealthTargetDefinition(targetName, url, timeoutMs));
        }
        return result;
    }

    private long parseTimeoutMs(String targetName, Object rawTimeout) {
        if (rawTimeout == null) {
            return DEFAULT_HEALTH_TIMEOUT_MS;
        }
        if (rawTimeout instanceof Number num) {
            long value = num.longValue();
            if (value <= 0) {
                throw new IllegalArgumentException(
                        "'timeoutMs' for health target '" + targetName + "' must be positive");
            }
            return value;
        }
        throw new IllegalArgumentException(
                "'timeoutMs' for health target '" + targetName + "' must be a number");
    }

    private String requireNonBlankString(Object raw, String errorMessage) {
        if (!(raw instanceof String str) || str.isBlank()) {
            throw new IllegalArgumentException(errorMessage);
        }
        return str.trim();
    }
}
