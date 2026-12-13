package com.racpr.controller.incident;

import java.util.List;
import java.util.Objects;

/**
 * Result of an administrator approve/reject decision on a {@code PENDING_APPROVAL} incident.
 */
public record ApprovalOutcome(
        Status status,
        Incident incident,
        List<String> failedGates,
        String message) {

    public enum Status {
        APPROVED,
        REJECTED,
        NOT_FOUND,
        CONFLICT,
        GATE_FAILED
    }

    public ApprovalOutcome {
        Objects.requireNonNull(status, "status must not be null");
        failedGates = failedGates == null ? List.of() : List.copyOf(failedGates);
    }

    public static ApprovalOutcome approved(Incident incident) {
        return new ApprovalOutcome(Status.APPROVED, incident, List.of(), "Approved and enqueued");
    }

    public static ApprovalOutcome rejected(Incident incident) {
        return new ApprovalOutcome(Status.REJECTED, incident, List.of(), "Rejected and escalated");
    }

    public static ApprovalOutcome notFound(String id) {
        return new ApprovalOutcome(Status.NOT_FOUND, null, List.of(), "Incident not found: " + id);
    }

    public static ApprovalOutcome conflict(String message) {
        return new ApprovalOutcome(Status.CONFLICT, null, List.of(), message);
    }

    public static ApprovalOutcome gateFailed(Incident incident, List<String> failedGates, String message) {
        return new ApprovalOutcome(Status.GATE_FAILED, incident, failedGates, message);
    }
}
