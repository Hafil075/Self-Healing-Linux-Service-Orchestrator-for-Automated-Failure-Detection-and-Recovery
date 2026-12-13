package com.racpr.controller.policy;

import com.racpr.common.model.ActionType;
import com.racpr.controller.config.PolicyProperties;
import com.racpr.controller.dependency.RestartMode;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.util.Objects;

/**
 * Enforces per-action auto-approval via {@code policy.autoApprove} and per-service
 * {@link RestartMode} profiles for {@code RESTART_SERVICE}.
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
        if (candidate.type() == ActionType.RESTART_SERVICE) {
            RestartMode mode = context.dependencyGraph()
                    .restartModeOf(candidate.targetService())
                    .orElse(RestartMode.APPROVAL);
            return switch (mode) {
                case AUTO -> GateResult.pass(
                        "Action type RESTART_SERVICE for '" + candidate.targetService()
                                + "' is auto-approved by profile");
                case NEVER -> GateResult.fail(
                        "Action type RESTART_SERVICE refused: profile forbids restart for '"
                                + candidate.targetService() + "'");
                case APPROVAL -> GateResult.approvalRequired(
                        "Action type " + candidate.type() + " requires administrator approval");
            };
        }
        if (policy.getAutoApprove().contains(candidate.type())) {
            return GateResult.pass("Action type " + candidate.type() + " is auto-approved");
        }
        return GateResult.approvalRequired("Action type " + candidate.type() + " requires administrator approval");
    }
}
