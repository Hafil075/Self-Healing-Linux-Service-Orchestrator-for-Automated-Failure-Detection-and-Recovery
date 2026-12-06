package com.racpr.controller.policy;

import com.racpr.common.model.ActionType;
import com.racpr.controller.config.PolicyProperties;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.util.Objects;

/**
 * Ensures only configured action types and target services are permitted.
 */
@Component
@Order(1)
public class WhitelistGate implements SafetyGate {

    private final PolicyProperties policy;

    public WhitelistGate(PolicyProperties policy) {
        this.policy = Objects.requireNonNull(policy, "policy must not be null");
    }

    @Override
    public String name() {
        return "WhitelistGate";
    }

    @Override
    public GateResult evaluate(ActionCandidate candidate, IncidentContext context) {
        if (!policy.getWhitelist().getActions().contains(candidate.type())) {
            return GateResult.fail("Action type " + candidate.type() + " is not in policy.whitelist.actions");
        }
        if (candidate.type() != ActionType.WAIT
                && !policy.getWhitelist().getServices().contains(candidate.targetService())) {
            return GateResult.fail("Target service '" + candidate.targetService()
                    + "' is not in policy.whitelist.services");
        }
        return GateResult.pass("Action type and target service are whitelisted");
    }
}
