package com.racpr.controller.verification;

import java.util.Objects;

/**
 * Result of a verification evaluation step, including whether a reversibility/rollback note applies.
 */
public record VerificationOutcome(
        VerificationStatus status,
        String detail,
        Boolean actionReversible) {

    public VerificationOutcome {
        Objects.requireNonNull(status, "status must not be null");
        if (detail == null || detail.isBlank()) {
            throw new IllegalArgumentException("detail must not be blank");
        }
    }
}
