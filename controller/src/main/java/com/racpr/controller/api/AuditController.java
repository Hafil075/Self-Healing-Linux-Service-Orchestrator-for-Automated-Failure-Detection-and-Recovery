package com.racpr.controller.api;

import com.racpr.controller.audit.AuditEntry;
import com.racpr.controller.audit.AuditLog;
import com.racpr.controller.audit.FileAuditLog;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Objects;

/**
 * Read-only REST endpoint returning recent {@link AuditEntry} records from the audit log tail.
 */
@RestController
@RequestMapping("/api/v1/audit")
public class AuditController {

    private final AuditLog auditLog;

    public AuditController(AuditLog auditLog) {
        this.auditLog = Objects.requireNonNull(auditLog, "auditLog must not be null");
    }

    @GetMapping
    public ResponseEntity<List<AuditEntry>> getAuditEntries(
            @RequestParam(name = "limit", defaultValue = "100") int limit) {
        if (limit < 0) {
            return ResponseEntity.badRequest().build();
        }
        int capped = Math.min(limit, FileAuditLog.MAX_TAIL_LIMIT);
        return ResponseEntity.ok(auditLog.tail(capped));
    }
}
