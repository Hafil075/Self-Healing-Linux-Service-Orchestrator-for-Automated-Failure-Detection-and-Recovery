package com.racpr.controller.incident;

/**
 * Lifecycle states of a RACPR incident.
 */
public enum IncidentStatus {
    OPEN,
    DIAGNOSED,
    PENDING_APPROVAL,
    ACTION_APPROVED,
    ACTION_EXECUTED,
    VERIFYING,
    RESOLVED,
    ROLLED_BACK,
    ESCALATED;

    public boolean isTerminal() {
        return this == RESOLVED || this == ROLLED_BACK;
    }
}
