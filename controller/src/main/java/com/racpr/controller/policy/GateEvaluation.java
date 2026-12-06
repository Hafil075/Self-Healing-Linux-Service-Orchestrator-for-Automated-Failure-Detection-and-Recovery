package com.racpr.controller.policy;

import java.util.Objects;

/**
 * Named evaluation output combining a {@link SafetyGate} name with its {@link GateResult}.
 */
public record GateEvaluation(String gateName, GateResult result) {

    public GateEvaluation {
        if (gateName == null || gateName.isBlank()) {
            throw new IllegalArgumentException("gateName must not be blank");
        }
        Objects.requireNonNull(result, "result must not be null");
    }
}
