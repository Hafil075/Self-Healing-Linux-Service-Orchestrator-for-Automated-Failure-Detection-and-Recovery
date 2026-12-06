package com.racpr.controller.policy;

import com.racpr.controller.config.PolicyProperties;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.util.Objects;

/**
 * Restricts automatic execution to action types configured in {@code policy.autoApprove}.
 */
@Component
@Order(2)
public class PermissionGate implements SafetyGate {

    private final PolicyProperties policy;

    public PermissionGate(PolicyProperties policy) {
        this.policy = Objects.requireNonNull(policy, "policy must not be null");
    }

    @Override
    public String name() {
        return "PermissionGate";
    }

    @Override
    public GateResult evaluate(ActionCandidate candidate, IncidentContext context) {
        if (policy.getAutoApprove().contains(candidate.type())) {
            return GateResult.pass("Action type " + candidate.type() + " is auto-approved");
        }
        return GateResult.fail("Action type " + candidate.type() + " requires administrator approval");
    }
}
