package com.racpr.controller.policy;

import com.racpr.controller.config.PolicyProperties;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.util.Objects;

/**
 * Limits action blast radius based on the number of transitive downstream dependents.
 */
@Component
@Order(5)
public class ImpactGate implements SafetyGate {

    private final PolicyProperties policy;

    public ImpactGate(PolicyProperties policy) {
        this.policy = Objects.requireNonNull(policy, "policy must not be null");
    }

    @Override
    public String name() {
        return "ImpactGate";
    }

    @Override
    public GateResult evaluate(ActionCandidate candidate, IncidentContext context) {
        int blastRadius = candidate.targetService() == null
                ? 0
                : context.dependencyGraph().transitiveDownstream(candidate.targetService()).size();
        int maxBlastRadius = policy.getMaxBlastRadius();
        if (blastRadius > maxBlastRadius) {
            return GateResult.fail("Blast radius " + blastRadius + " for '" + candidate.targetService()
                    + "' exceeds policy.maxBlastRadius (" + maxBlastRadius + ")");
        }
        return GateResult.pass("Blast radius " + blastRadius + " is within limit (" + maxBlastRadius + ")");
    }
}
