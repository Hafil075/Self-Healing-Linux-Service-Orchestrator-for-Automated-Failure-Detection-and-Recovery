package com.racpr.controller.policy;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Evaluates every {@link SafetyGate} for each {@link ActionCandidate} without short-circuiting.
 * A candidate passes only when every gate passes.
 */
@Component
public class PolicyGuard {

    private final List<SafetyGate> gates;

    public PolicyGuard(List<SafetyGate> gates) {
        Objects.requireNonNull(gates, "gates must not be null");
        if (gates.isEmpty()) {
            throw new IllegalArgumentException("PolicyGuard requires at least one SafetyGate");
        }
        this.gates = List.copyOf(gates);
    }

    public PolicyDecision evaluate(ActionCandidate candidate, IncidentContext context) {
        return evaluateInternal(candidate, context, false);
    }

    /**
     * Re-evaluates all safety gates except {@link PermissionGate} prior to executing a human-approved action.
     */
    public PolicyDecision evaluateWithoutPermissionGate(ActionCandidate candidate, IncidentContext context) {
        return evaluateInternal(candidate, context, true);
    }

    private PolicyDecision evaluateInternal(
            ActionCandidate candidate,
            IncidentContext context,
            boolean skipPermissionGate) {
        Objects.requireNonNull(candidate, "candidate must not be null");
        Objects.requireNonNull(context, "context must not be null");

        List<GateEvaluation> evaluations = new ArrayList<>(gates.size());
        boolean allPassed = true;
        for (SafetyGate gate : gates) {
            if (skipPermissionGate && "PermissionGate".equals(gate.name())) {
                continue;
            }
            GateResult result = gate.evaluate(candidate, context);
            evaluations.add(new GateEvaluation(gate.name(), result));
            if (!result.passed()) {
                allPassed = false;
            }
        }
        return new PolicyDecision(candidate, allPassed, evaluations);
    }

    public List<PolicyDecision> evaluateAll(List<ActionCandidate> candidates, IncidentContext context) {
        Objects.requireNonNull(candidates, "candidates must not be null");
        List<PolicyDecision> decisions = new ArrayList<>(candidates.size());
        for (ActionCandidate candidate : candidates) {
            decisions.add(evaluate(candidate, context));
        }
        return List.copyOf(decisions);
    }
}
