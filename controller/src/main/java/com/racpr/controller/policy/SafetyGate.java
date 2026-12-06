package com.racpr.controller.policy;

/**
 * Independent safety check evaluated by {@link PolicyGuard} before risk ranking.
 */
public interface SafetyGate {

    String name();

    GateResult evaluate(ActionCandidate candidate, IncidentContext context);
}
