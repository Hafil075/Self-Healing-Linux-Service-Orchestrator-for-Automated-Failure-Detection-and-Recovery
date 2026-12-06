package com.racpr.common.model;

import java.time.Instant;

public record ActionResult(
        String actionId,
        boolean success,
        String summary,
        long durationMs,
        Instant finishedAt) {

    public ActionResult {
        if (actionId == null || actionId.isBlank()) {
            throw new IllegalArgumentException("actionId must not be blank");
        }
        if (durationMs < 0) {
            throw new IllegalArgumentException("durationMs must not be negative");
        }
        if (finishedAt == null) {
            throw new IllegalArgumentException("finishedAt must not be null");
        }
    }
}
