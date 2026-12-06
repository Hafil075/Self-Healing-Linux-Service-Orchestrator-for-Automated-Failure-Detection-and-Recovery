package com.racpr.controller.risk;

import com.racpr.controller.policy.ActionCandidate;

import java.util.Objects;

/**
 * Risk breakdown for a candidate action that passed all Policy Guard safety gates.
 */
public record ScoredAction(
        ActionCandidate candidate,
        double riskScore,
        double blastScore,
        double disruptionScore,
        double uncertaintyScore,
        double irreversibilityScore) {

    public ScoredAction {
        Objects.requireNonNull(candidate, "candidate must not be null");
    }
}
