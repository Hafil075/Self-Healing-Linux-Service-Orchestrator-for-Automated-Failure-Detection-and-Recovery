package com.racpr.controller.audit;

import java.time.Instant;
import java.util.Objects;

/**
 * Immutable security and remediation audit log entry persisted as JSON Lines.
 */
public record AuditEntry(
        Instant ts,
        String incidentId,
        String hostId,
        String type,
        String detail,
        String actor) {

    public static final int MAX_DETAIL_LENGTH = 2000;

    public AuditEntry {
        Objects.requireNonNull(ts, "ts must not be null");
        if (type == null || type.isBlank()) {
            throw new IllegalArgumentException("type must not be blank");
        }
        actor = (actor == null || actor.isBlank()) ? "system" : actor;
        if (detail != null && detail.length() > MAX_DETAIL_LENGTH) {
            detail = detail.substring(0, MAX_DETAIL_LENGTH);
        }
    }
}
