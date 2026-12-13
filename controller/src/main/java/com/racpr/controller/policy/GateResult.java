package com.racpr.controller.policy;

/**
 * Result returned by a single {@link SafetyGate}.
 */
public record GateResult(boolean passed, boolean approvalRequired, String reason) {

    public GateResult {
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("reason must not be blank");
        }
        if (passed && approvalRequired) {
            throw new IllegalArgumentException("GateResult cannot be both passed and approvalRequired");
        }
    }

    public GateResult(boolean passed, String reason) {
        this(passed, false, reason);
    }

    public static GateResult pass(String reason) {
        return new GateResult(true, false, reason);
    }

    public static GateResult fail(String reason) {
        return new GateResult(false, false, reason);
    }

    public static GateResult approvalRequired(String reason) {
        return new GateResult(false, true, reason);
    }
}
