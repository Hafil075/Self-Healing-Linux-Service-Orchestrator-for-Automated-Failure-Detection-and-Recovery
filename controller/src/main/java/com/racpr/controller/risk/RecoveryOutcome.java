package com.racpr.controller.risk;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Outcome of {@link RiskEvaluator}: either a ranked approved action or controller-internal {@code ESCALATE}.
 */
public record RecoveryOutcome(
        boolean escalate,
        Optional<ScoredAction> chosenAction,
        List<ScoredAction> rankedCandidates) {

    public RecoveryOutcome {
        Objects.requireNonNull(chosenAction, "chosenAction must not be null");
        Objects.requireNonNull(rankedCandidates, "rankedCandidates must not be null");
        rankedCandidates = List.copyOf(rankedCandidates);
    }

    public static RecoveryOutcome escalateOutcome() {
        return new RecoveryOutcome(true, Optional.empty(), List.of());
    }

    public static RecoveryOutcome approved(List<ScoredAction> rankedCandidates) {
        if (rankedCandidates == null || rankedCandidates.isEmpty()) {
            return escalateOutcome();
        }
        return new RecoveryOutcome(false, Optional.of(rankedCandidates.getFirst()), rankedCandidates);
    }
}
