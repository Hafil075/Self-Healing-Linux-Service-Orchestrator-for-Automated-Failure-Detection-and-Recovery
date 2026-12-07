package com.racpr.controller.incident;

import com.racpr.controller.diagnosis.Confidence;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Immutable incident record tracking lifecycle state, root-cause diagnosis, and ordered events.
 *
 * <p>An {@code ESCALATED} incident remains open ({@code closedAt == null}) until symptoms clear
 * across the configured consecutive snapshot window.
 */
public record Incident(
        String id,
        String hostId,
        IncidentStatus status,
        String rootCause,
        Confidence confidence,
        List<IncidentEvent> events,
        Instant openedAt,
        Instant closedAt) {

    public Incident {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("id must not be blank");
        }
        if (hostId == null || hostId.isBlank()) {
            throw new IllegalArgumentException("hostId must not be blank");
        }
        Objects.requireNonNull(status, "status must not be null");
        Objects.requireNonNull(events, "events must not be null");
        Objects.requireNonNull(openedAt, "openedAt must not be null");
        events = List.copyOf(events);
    }

    public boolean isOpen() {
        return closedAt == null && !status.isTerminal();
    }

    public long nextSequence() {
        return events.isEmpty() ? 1L : events.getLast().seq() + 1L;
    }

    public Incident appendEvent(String type, String detail, Instant at) {
        List<IncidentEvent> updated = new ArrayList<>(events.size() + 1);
        updated.addAll(events);
        updated.add(new IncidentEvent(nextSequence(), type, detail, at));
        return new Incident(id, hostId, status, rootCause, confidence, updated, openedAt, closedAt);
    }

    public Incident withStatus(IncidentStatus newStatus, Instant newClosedAt) {
        return new Incident(id, hostId, newStatus, rootCause, confidence, events, openedAt, newClosedAt);
    }

    public Incident withDiagnosis(String newRootCause, Confidence newConfidence, IncidentStatus newStatus) {
        return new Incident(id, hostId, newStatus, newRootCause, newConfidence, events, openedAt, closedAt);
    }
}
