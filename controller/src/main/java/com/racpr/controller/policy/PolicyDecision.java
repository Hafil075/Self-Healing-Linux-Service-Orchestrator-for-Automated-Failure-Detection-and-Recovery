package com.racpr.controller.policy;

import java.util.List;
import java.util.Objects;

/**
 * Complete Policy Guard evaluation outcome across all safety gates for a single candidate.
 */
public record PolicyDecision(
        ActionCandidate candidate,
        boolean approved,
        List<GateEvaluation> gateEvaluations) {

    public PolicyDecision {
        Objects.requireNonNull(candidate, "candidate must not be null");
        Objects.requireNonNull(gateEvaluations, "gateEvaluations must not be null");
        gateEvaluations = List.copyOf(gateEvaluations);
    }
}
