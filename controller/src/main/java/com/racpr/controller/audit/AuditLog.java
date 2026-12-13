package com.racpr.controller.audit;

import java.util.List;

/**
 * Append-only audit trail for incident decisions, approvals, actions, and verifications.
 */
public interface AuditLog {

    void record(AuditEntry entry);

    List<AuditEntry> tail(int limit);
}
