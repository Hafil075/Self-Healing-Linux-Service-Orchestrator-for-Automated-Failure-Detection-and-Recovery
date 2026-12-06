package com.racpr.controller.incident;

import java.time.Instant;
import java.util.Objects;

/**
 * Immutable ordered audit entry inside an {@link Incident}.
 */
public record IncidentEvent(
        long seq,
        String type,
        String detail,
        Instant at) {

    public IncidentEvent {
        if (seq <= 0) {
            throw new IllegalArgumentException("seq must be positive");
        }
        if (type == null || type.isBlank()) {
            throw new IllegalArgumentException("type must not be blank");
        }
        if (detail == null || detail.isBlank()) {
            throw new IllegalArgumentException("detail must not be blank");
        }
        Objects.requireNonNull(at, "at must not be null");
    }
}
