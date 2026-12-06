package com.racpr.controller.diagnosis;

import java.util.Objects;

/**
 * A single piece of telemetry or dependency evidence supporting a {@link Diagnosis}.
 */
public record EvidenceItem(String description, String source) {

    public EvidenceItem {
        if (description == null || description.isBlank()) {
            throw new IllegalArgumentException("description must not be blank");
        }
        if (source == null || source.isBlank()) {
            throw new IllegalArgumentException("source must not be blank");
        }
    }
}
