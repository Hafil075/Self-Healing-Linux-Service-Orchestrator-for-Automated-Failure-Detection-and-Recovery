package com.racpr.controller.policy;

import com.racpr.common.model.ActionType;
import com.racpr.controller.config.PolicyProperties;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Ensures only configured action types and target services are permitted,
 * enforcing both the global policy whitelist and any service-profile {@code allowedActions}.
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
            return GateResult.fail(
                    "Action type " + candidate.type() + " is not in policy.whitelist.actions (global whitelist)");
        }
        if (candidate.type() != ActionType.WAIT
                && !policy.getWhitelist().getServices().contains(candidate.targetService())) {
            return GateResult.fail("Target service '" + candidate.targetService()
                    + "' is not in policy.whitelist.services (global whitelist)");
        }
        if (candidate.type() != ActionType.WAIT) {
            Optional<List<ActionType>> profileActions =
                    context.dependencyGraph().allowedActionsOf(candidate.targetService());
            if (profileActions.isPresent() && !profileActions.get().contains(candidate.type())) {
                return GateResult.fail("Action type " + candidate.type()
                        + " is not in service profile allowedActions for '" + candidate.targetService() + "'");
            }
        }
        return GateResult.pass("Action type and target service are whitelisted");
    }
}
