package com.racpr.common.model;

import java.time.Duration;

public record ActionCommand(
        String actionId,
        String hostId,
        ActionType type,
        String targetService,
        Duration timeout) {

    public ActionCommand {
        if (actionId == null || actionId.isBlank()) {
            throw new IllegalArgumentException("actionId must not be blank");
        }
        if (hostId == null || hostId.isBlank()) {
            throw new IllegalArgumentException("hostId must not be blank");
        }
        if (type == null) {
            throw new IllegalArgumentException("type must not be null");
        }
        if (type != ActionType.WAIT && (targetService == null || targetService.isBlank())) {
            throw new IllegalArgumentException("targetService must not be blank for " + type);
        }
        if (timeout == null || timeout.isNegative() || timeout.isZero()) {
            throw new IllegalArgumentException("timeout must be positive");
        }
    }
}
