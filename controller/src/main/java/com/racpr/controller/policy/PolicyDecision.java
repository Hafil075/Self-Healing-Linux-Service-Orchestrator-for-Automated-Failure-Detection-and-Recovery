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

    /**
     * Returns true when this candidate did not auto-pass all gates, yet every failing gate
     * failed strictly because administrator approval is required.
     */
    public boolean isApprovable() {
        if (approved || gateEvaluations.isEmpty()) {
            return false;
        }
        boolean sawApprovalRequired = false;
        for (GateEvaluation evaluation : gateEvaluations) {
            GateResult result = evaluation.result();
            if (result.approvalRequired()) {
                sawApprovalRequired = true;
            } else if (!result.passed()) {
                return false;
            }
        }
        return sawApprovalRequired;
    }
}
