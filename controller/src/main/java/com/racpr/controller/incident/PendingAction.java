package com.racpr.controller.incident;

import com.racpr.common.model.ActionType;

import java.time.Instant;
import java.util.Objects;

/**
 * Candidate recovery action awaiting explicit administrator approval on a {@code PENDING_APPROVAL} incident.
 */
public record PendingAction(
        ActionType type,
        String targetService,
        String rationale,
        double riskScore,
        Instant requestedAt) {

    public PendingAction {
        Objects.requireNonNull(type, "type must not be null");
        if (targetService == null || targetService.isBlank()) {
            throw new IllegalArgumentException("targetService must not be blank");
        }
        if (rationale == null || rationale.isBlank()) {
            throw new IllegalArgumentException("rationale must not be blank");
        }
        Objects.requireNonNull(requestedAt, "requestedAt must not be null");
    }
}
