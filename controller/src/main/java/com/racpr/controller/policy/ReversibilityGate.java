package com.racpr.controller.policy;

import com.racpr.common.model.ActionType;
import com.racpr.controller.config.PolicyProperties;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.util.Objects;

/**
 * Enforces reversibility policy: {@code START_SERVICE} is reversible, whereas {@code RESTART_SERVICE} is not.
 */
@Component
@Order(4)
public class ReversibilityGate implements SafetyGate {

    private final PolicyProperties policy;

    public ReversibilityGate(PolicyProperties policy) {
        this.policy = Objects.requireNonNull(policy, "policy must not be null");
    }

    @Override
    public String name() {
        return "ReversibilityGate";
    }

    public static boolean isReversible(ActionType type) {
        return type == ActionType.START_SERVICE
                || type == ActionType.WAIT
                || type == ActionType.DEEP_HEALTH_CHECK;
    }

    @Override
    public GateResult evaluate(ActionCandidate candidate, IncidentContext context) {
        if (policy.isRequireReversible() && !isReversible(candidate.type())) {
            return GateResult.fail("Action type " + candidate.type()
                    + " is irreversible and policy.requireReversible is enabled");
        }
        return GateResult.pass(isReversible(candidate.type())
                ? "Action type " + candidate.type() + " is reversible"
                : "Irreversible action allowed because policy.requireReversible is false");
    }
}
