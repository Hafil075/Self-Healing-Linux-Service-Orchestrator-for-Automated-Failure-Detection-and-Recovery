package com.racpr.agent.collect;

import com.racpr.common.model.HealthCheckResult;

public interface HealthChecker {
    HealthCheckResult check(HealthTarget target);
}
