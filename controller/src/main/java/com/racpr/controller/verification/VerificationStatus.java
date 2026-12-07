package com.racpr.controller.verification;

/**
 * Outcome of evaluating a telemetry snapshot during an incident's {@code VERIFYING} phase.
 */
public enum VerificationStatus {
    IN_PROGRESS,
    PASSED,
    FAILED
}
