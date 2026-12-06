package com.racpr.controller.api;

import com.racpr.common.model.TelemetrySnapshot;
import com.racpr.controller.telemetry.TelemetryService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * REST intake endpoint for agent telemetry snapshots.
 */
@RestController
@RequestMapping("/api/v1/telemetry")
public class TelemetryController {

    private final TelemetryService telemetryService;

    public TelemetryController(TelemetryService telemetryService) {
        this.telemetryService = telemetryService;
    }

    @PostMapping
    public ResponseEntity<Void> ingest(@RequestBody TelemetrySnapshot snapshot) {
        if (snapshot == null) {
            throw new IllegalArgumentException("TelemetrySnapshot must not be null");
        }
        if (snapshot.hostId() == null || snapshot.hostId().isBlank()) {
            throw new IllegalArgumentException("hostId must not be blank");
        }
        if (snapshot.services() == null) {
            throw new IllegalArgumentException("services must not be null");
        }
        if (snapshot.healthChecks() == null) {
            throw new IllegalArgumentException("healthChecks must not be null");
        }

        telemetryService.recordSnapshot(snapshot);
        return ResponseEntity.accepted().build();
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ProblemDetail> handleValidationFailure(IllegalArgumentException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, ex.getMessage());
        return ResponseEntity.badRequest().body(problem);
    }
}
