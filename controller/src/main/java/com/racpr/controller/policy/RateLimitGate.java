package com.racpr.controller.policy;

import com.racpr.controller.config.PolicyProperties;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

/**
 * Prevents restart/recovery loops by capping actions per host and service within a rolling window.
 */
@Component
@Order(6)
public class RateLimitGate implements SafetyGate {

    private final PolicyProperties policy;
    private final ActionHistory actionHistory;
    private final Clock clock;

    public RateLimitGate(PolicyProperties policy, ActionHistory actionHistory, Clock clock) {
        this.policy = Objects.requireNonNull(policy, "policy must not be null");
        this.actionHistory = Objects.requireNonNull(actionHistory, "actionHistory must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    @Override
    public String name() {
        return "RateLimitGate";
    }

    @Override
    public GateResult evaluate(ActionCandidate candidate, IncidentContext context) {
        int maxActions = policy.getRateLimit().getMaxActions();
        long windowMinutes = policy.getRateLimit().getWindowMinutes();
        Instant since = clock.instant().minus(Duration.ofMinutes(windowMinutes));

        int recentCount = actionHistory.countRecent(candidate.hostId(), candidate.targetService(), since);
        if (recentCount >= maxActions) {
            return GateResult.fail("Rate limit exceeded for host '" + candidate.hostId()
                    + "' service '" + candidate.targetService() + "': " + recentCount
                    + " actions in the last " + windowMinutes + " minutes (max " + maxActions + ")");
        }
        return GateResult.pass("Recent action count " + recentCount + " is below limit (" + maxActions
                + " per " + windowMinutes + " minutes)");
    }
}
