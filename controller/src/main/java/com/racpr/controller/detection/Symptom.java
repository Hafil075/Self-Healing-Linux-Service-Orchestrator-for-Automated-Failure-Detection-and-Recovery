package com.racpr.controller.detection;

import java.util.Objects;

/**
 * A single abnormal condition observed in telemetry for a known service or health target.
 */
public record Symptom(
        SymptomType type,
        String serviceName,
        String healthTarget,
        String detail) {

    public Symptom {
        Objects.requireNonNull(type, "type must not be null");
        if (detail == null || detail.isBlank()) {
            throw new IllegalArgumentException("detail must not be blank");
        }
    }
}
