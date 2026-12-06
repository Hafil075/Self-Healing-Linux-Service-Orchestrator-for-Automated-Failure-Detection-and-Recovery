package com.racpr.controller.dependency;

import org.springframework.stereotype.Component;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.error.YAMLException;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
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
            result.put(serviceName, new ServiceDefinition(serviceName, dependsOn, importance, healthTarget));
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
