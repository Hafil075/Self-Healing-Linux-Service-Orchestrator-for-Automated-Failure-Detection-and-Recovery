package com.racpr.controller.risk;

import com.racpr.common.model.ActionType;
import com.racpr.controller.config.PolicyProperties;
import com.racpr.controller.diagnosis.Confidence;
import com.racpr.controller.policy.ActionCandidate;
import com.racpr.controller.policy.IncidentContext;
import com.racpr.controller.policy.PolicyDecision;
import com.racpr.controller.policy.ReversibilityGate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * Ranks only candidates that passed every {@link com.racpr.controller.policy.SafetyGate}
 * using {@code R(a) = w1*B(a) + w2*D(a) + w3*U(a) + w4*I(a)}.
 *
 * <p>If no candidate passed all gates, returns an internal {@code ESCALATE} outcome.
 */
@Component
public class RiskEvaluator {

    private final PolicyProperties policy;

    public RiskEvaluator(PolicyProperties policy) {
        this.policy = Objects.requireNonNull(policy, "policy must not be null");
    }

    public RecoveryOutcome evaluate(List<PolicyDecision> decisions, IncidentContext context) {
        Objects.requireNonNull(decisions, "decisions must not be null");
        Objects.requireNonNull(context, "context must not be null");

        List<ScoredAction> approved = new ArrayList<>();
        for (PolicyDecision decision : decisions) {
            if (!decision.approved()) {
                continue;
            }
            approved.add(score(decision.candidate(), context));
        }

        if (approved.isEmpty()) {
            return RecoveryOutcome.escalateOutcome();
        }

        approved.sort(Comparator.comparingDouble(ScoredAction::riskScore));
        return RecoveryOutcome.approved(approved);
    }

    /**
     * Ranks candidates that failed strictly for administrator approval using the standard risk formula.
     */
    public java.util.Optional<ScoredAction> selectBestApprovable(
            List<PolicyDecision> decisions,
            IncidentContext context) {
        Objects.requireNonNull(decisions, "decisions must not be null");
        Objects.requireNonNull(context, "context must not be null");

        return decisions.stream()
                .filter(PolicyDecision::isApprovable)
                .map(decision -> score(decision.candidate(), context))
                .min(Comparator.comparingDouble(ScoredAction::riskScore));
    }

    private ScoredAction score(ActionCandidate candidate, IncidentContext context) {
        int downstreamCount = candidate.targetService() == null
                ? 0
                : context.dependencyGraph().transitiveDownstream(candidate.targetService()).size();
        int denominator = Math.max(1, policy.getMaxBlastRadius());
        double blast = Math.min(1.0, (double) downstreamCount / denominator);

        double disruption = switch (candidate.type()) {
            case WAIT -> 0.0;
            case DEEP_HEALTH_CHECK -> 0.1;
            case START_SERVICE -> 0.3;
            case RESTART_SERVICE -> 0.8;
            case CLEAN_PATH -> 0.6;
        };

        Confidence confidence = context.diagnosis().confidence();
        double uncertainty = switch (confidence) {
            case HIGH -> 0.1;
            case MEDIUM -> 0.5;
            case LOW -> 0.9;
        };

        double irreversibility = ReversibilityGate.isReversible(candidate.type()) ? 0.0 : 1.0;

        PolicyProperties.RiskWeights weights = policy.getRiskWeights();
        double totalRisk = weights.getW1() * blast
                + weights.getW2() * disruption
                + weights.getW3() * uncertainty
                + weights.getW4() * irreversibility;

        return new ScoredAction(candidate, totalRisk, blast, disruption, uncertainty, irreversibility);
    }
}
