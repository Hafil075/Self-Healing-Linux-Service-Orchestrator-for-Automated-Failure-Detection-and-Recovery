package com.racpr.controller.api;

import com.racpr.controller.incident.ApprovalOutcome;
import com.racpr.controller.incident.Incident;
import com.racpr.controller.incident.IncidentService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * REST endpoints for inspecting controller incidents and approving or rejecting pending actions.
 */
@RestController
@RequestMapping("/api/v1/incidents")
public class IncidentController {

    private final IncidentService incidentService;

    public IncidentController(IncidentService incidentService) {
        this.incidentService = incidentService;
    }

    @GetMapping
    public List<Incident> listIncidents() {
        return incidentService.listIncidents();
    }

    @GetMapping("/{id}")
    public ResponseEntity<Incident> getIncident(@PathVariable String id) {
        return incidentService.getIncident(id)
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    @PostMapping("/{id}/approve")
    public ResponseEntity<?> approveIncident(
            @PathVariable String id,
            @RequestBody(required = false) ApprovalDecisionRequest request) {
        String comment = request != null ? request.comment() : null;
        if (comment != null && comment.length() > 500) {
            return ResponseEntity.badRequest().body(Map.of("error", "comment must not exceed 500 characters"));
        }
        ApprovalOutcome outcome = incidentService.approve(id, comment);
        return mapApprovalOutcome(outcome);
    }

    @PostMapping("/{id}/reject")
    public ResponseEntity<?> rejectIncident(
            @PathVariable String id,
            @RequestBody(required = false) ApprovalDecisionRequest request) {
        String comment = request != null ? request.comment() : null;
        if (comment != null && comment.length() > 500) {
            return ResponseEntity.badRequest().body(Map.of("error", "comment must not exceed 500 characters"));
        }
        ApprovalOutcome outcome = incidentService.reject(id, comment);
        return mapApprovalOutcome(outcome);
    }

    private ResponseEntity<?> mapApprovalOutcome(ApprovalOutcome outcome) {
        return switch (outcome.status()) {
            case APPROVED, REJECTED -> ResponseEntity.ok(outcome.incident());
            case NOT_FOUND -> ResponseEntity.notFound().build();
            case CONFLICT -> ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("error", outcome.message()));
            case GATE_FAILED -> ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of(
                            "error", outcome.message(),
                            "failedGates", outcome.failedGates()));
        };
    }

    public record ApprovalDecisionRequest(String comment) {}
}
