package com.racpr.controller.dependency;

import com.racpr.common.model.ActionType;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Immutable definition of a single service node and its optional recovery profile in the dependency graph.
 */
public record ServiceDefinition(
        String name,
        List<String> dependsOn,
        ServiceImportance importance,
        String healthTarget,
        String unit,
        List<ActionType> allowedActions,
        RestartMode restart,
        String diskMount,
        Integer diskThresholdPercent) {

    public ServiceDefinition(
            String name,
            List<String> dependsOn,
            ServiceImportance importance,
            String healthTarget) {
        this(
                name,
                dependsOn,
                importance,
                healthTarget,
                name != null ? name + ".service" : null,
                null,
                RestartMode.APPROVAL,
                null,
                null);
    }

    public ServiceDefinition {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("Service name must not be blank");
        }
        Objects.requireNonNull(dependsOn, "dependsOn must not be null");
        Objects.requireNonNull(importance, "importance must not be null");
        dependsOn = List.copyOf(dependsOn);

        if (unit == null || unit.isBlank()) {
            unit = name + ".service";
        }
        if (allowedActions != null) {
            allowedActions = List.copyOf(allowedActions);
        }
        if (restart == null) {
            restart = RestartMode.APPROVAL;
        }
        if (diskMount != null && diskMount.isBlank()) {
            throw new IllegalArgumentException("diskMount for service '" + name + "' must not be blank");
        }
        if (diskMount != null && diskThresholdPercent == null) {
            throw new IllegalArgumentException(
                    "Service '" + name + "' defines diskMount without diskThresholdPercent");
        }
        if (diskMount == null && diskThresholdPercent != null) {
            throw new IllegalArgumentException(
                    "Service '" + name + "' defines diskThresholdPercent without diskMount");
        }
        if (diskThresholdPercent != null && (diskThresholdPercent < 1 || diskThresholdPercent > 100)) {
            throw new IllegalArgumentException(
                    "Service '" + name + "' diskThresholdPercent must be between 1 and 100, got: "
                            + diskThresholdPercent);
        }
        if (allowedActions != null && allowedActions.contains(ActionType.CLEAN_PATH) && diskMount == null) {
            throw new IllegalArgumentException(
                    "Service '" + name + "' allows CLEAN_PATH without diskMount");
        }
    }

    public Optional<String> optionalHealthTarget() {
        return Optional.ofNullable(healthTarget);
    }
}
