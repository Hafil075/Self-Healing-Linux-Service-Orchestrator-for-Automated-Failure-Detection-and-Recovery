package com.racpr.controller.policy;

/**
 * Result returned by a single {@link SafetyGate}.
 */
public record GateResult(boolean passed, String reason) {

    public GateResult {
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("reason must not be blank");
        }
    }

    public static GateResult pass(String reason) {
        return new GateResult(true, reason);
    }

    public static GateResult fail(String reason) {
        return new GateResult(false, reason);
    }
}
