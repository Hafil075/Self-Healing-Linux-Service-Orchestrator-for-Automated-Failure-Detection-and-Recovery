package com.racpr.controller.diagnosis;

import java.util.Map;

/**
 * Additional contextual state passed into {@link DiagnosisEngine}, including consecutive
 * unhealthy health-target streaks and the configured hang threshold.
 */
public record DiagnosisContext(
        Map<String, Integer> healthTargetStreaks,
        int hangThreshold) {

    public DiagnosisContext {
        healthTargetStreaks = healthTargetStreaks == null ? Map.of() : Map.copyOf(healthTargetStreaks);
        if (hangThreshold < 1) {
            throw new IllegalArgumentException("hangThreshold must be >= 1");
        }
    }

    public static DiagnosisContext empty() {
        return new DiagnosisContext(Map.of(), 3);
    }

    public int streakFor(String healthTarget) {
        if (healthTarget == null || healthTarget.isBlank()) {
            return 0;
        }
        return healthTargetStreaks.getOrDefault(healthTarget, 0);
    }
}
