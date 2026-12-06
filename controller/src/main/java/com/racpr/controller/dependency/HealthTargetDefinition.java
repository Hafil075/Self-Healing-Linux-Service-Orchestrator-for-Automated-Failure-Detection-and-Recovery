package com.racpr.controller.dependency;

/**
 * Immutable definition of an application-level health check target referenced by services.
 */
public record HealthTargetDefinition(String name, String url, long timeoutMs) {

    public HealthTargetDefinition {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("Health target name must not be blank");
        }
        if (url == null || url.isBlank()) {
            throw new IllegalArgumentException("Health target URL must not be blank");
        }
        if (timeoutMs <= 0) {
            throw new IllegalArgumentException("Health target timeoutMs must be positive");
        }
    }
}
