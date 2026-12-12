package com.racpr.common.model;

import java.time.Instant;

public record ServiceStatus(
        String serviceName,
        ActiveState activeState,
        String subState,
        int restartCount,
        Instant observedAt,
        Long memoryBytes) {

    public ServiceStatus(
            String serviceName,
            ActiveState activeState,
            String subState,
            int restartCount,
            Instant observedAt) {
        this(serviceName, activeState, subState, restartCount, observedAt, null);
    }
}
