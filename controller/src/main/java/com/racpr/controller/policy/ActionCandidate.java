package com.racpr.controller.policy;

import com.racpr.common.model.ActionType;

import java.util.Objects;

/**
 * Proposed recovery action awaiting Policy Guard evaluation and risk ranking.
 */
public record ActionCandidate(
        String hostId,
        ActionType type,
        String targetService,
        String rationale) {

    public ActionCandidate {
        if (hostId == null || hostId.isBlank()) {
            throw new IllegalArgumentException("hostId must not be blank");
        }
        Objects.requireNonNull(type, "type must not be null");
        if (type != ActionType.WAIT && (targetService == null || targetService.isBlank())) {
            throw new IllegalArgumentException("targetService must not be blank for " + type);
        }
        if (rationale == null || rationale.isBlank()) {
            throw new IllegalArgumentException("rationale must not be blank");
        }
    }
}
