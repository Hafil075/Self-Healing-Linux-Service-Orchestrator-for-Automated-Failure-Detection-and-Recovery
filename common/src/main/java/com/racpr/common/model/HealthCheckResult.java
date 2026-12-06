package com.racpr.common.model;

import java.time.Instant;

public record HealthCheckResult(
        String targetName,
        String url,
        Integer httpStatus,
        long latencyMs,
        boolean healthy,
        String errorMessage,
        Instant checkedAt) {
}
