package com.racpr.controller.policy;

import com.racpr.common.model.ActionType;
import com.racpr.common.model.ActiveState;
import com.racpr.common.model.ServiceStatus;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Enforces state and dependency preconditions before executing recovery actions.
 *
 * <p>In particular, restarting a service is refused whenever any transitive upstream dependency
 * is not {@link ActiveState#ACTIVE}.
 */
@Component
@Order(3)
public class PreconditionGate implements SafetyGate {

    @Override
    public String name() {
        return "PreconditionGate";
    }

    @Override
    public GateResult evaluate(ActionCandidate candidate, IncidentContext context) {
        String target = candidate.targetService();
        if (candidate.type() == ActionType.START_SERVICE) {
            Optional<ServiceStatus> status = context.serviceStatus(target);
            if (status.isEmpty()) {
                return GateResult.fail("Target service '" + target + "' state is missing from snapshot");
            }
            ActiveState state = status.get().activeState();
            if (state == ActiveState.ACTIVE) {
                return GateResult.fail("Target service '" + target + "' is already ACTIVE");
            }
            return GateResult.pass("Target service '" + target + "' is in state " + state + " and eligible to start");
        }

        if (candidate.type() == ActionType.RESTART_SERVICE) {
            List<String> nonActiveUpstreams = new ArrayList<>();
            for (String upstream : context.dependencyGraph().transitiveUpstream(target)) {
                Optional<ServiceStatus> upstreamStatus = context.serviceStatus(upstream);
                ActiveState state = upstreamStatus.map(ServiceStatus::activeState).orElse(ActiveState.UNKNOWN);
                if (state != ActiveState.ACTIVE) {
                    nonActiveUpstreams.add(upstream + " (state=" + state + ")");
                }
            }
            if (!nonActiveUpstreams.isEmpty()) {
                return GateResult.fail("Cannot restart '" + target + "' while upstream dependency "
                        + String.join(", ", nonActiveUpstreams) + " is not ACTIVE");
            }
            return GateResult.pass("All upstream dependencies of '" + target + "' are ACTIVE");
        }

        return GateResult.pass("Preconditions satisfied for " + candidate.type());
    }
}
