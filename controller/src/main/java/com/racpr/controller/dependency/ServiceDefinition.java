package com.racpr.controller.dependency;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Immutable definition of a single service node in the dependency graph.
 */
public record ServiceDefinition(
        String name,
        List<String> dependsOn,
        ServiceImportance importance,
        String healthTarget) {

    public ServiceDefinition {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("Service name must not be blank");
        }
        Objects.requireNonNull(dependsOn, "dependsOn must not be null");
        Objects.requireNonNull(importance, "importance must not be null");
        dependsOn = List.copyOf(dependsOn);
    }

    public Optional<String> optionalHealthTarget() {
        return Optional.ofNullable(healthTarget);
    }
}
