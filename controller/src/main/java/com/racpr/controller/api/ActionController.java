package com.racpr.controller.api;

import com.racpr.common.model.ActionCommand;
import com.racpr.common.model.ActionResult;
import com.racpr.controller.incident.IncidentService;
import com.racpr.controller.recovery.ActionQueue;
import com.racpr.controller.recovery.QueuedAction;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Optional;

/**
 * Pull-based agent action endpoints: agents poll pending commands and report execution results.
 */
@RestController
@RequestMapping("/api/v1")
public class ActionController {

    private final ActionQueue actionQueue;
    private final IncidentService incidentService;

    public ActionController(ActionQueue actionQueue, IncidentService incidentService) {
        this.actionQueue = actionQueue;
        this.incidentService = incidentService;
    }

    @GetMapping("/agents/{hostId}/actions/pending")
    public List<ActionCommand> getPendingActions(@PathVariable String hostId) {
        return actionQueue.dispatchPendingForHost(hostId);
    }

    @PostMapping("/actions/{actionId}/result")
    public ResponseEntity<QueuedAction> submitResult(
            @PathVariable String actionId,
            @RequestBody ActionResult result) {
        if (result == null) {
            throw new IllegalArgumentException("ActionResult must not be null");
        }
        if (!actionId.equals(result.actionId())) {
            throw new IllegalArgumentException(
                    "Path actionId '" + actionId + "' does not match body actionId '" + result.actionId() + "'");
        }
        Optional<QueuedAction> recorded = actionQueue.recordResult(result);
        if (recorded.isEmpty()) {
            return ResponseEntity.notFound().build();
        }
        QueuedAction completed = recorded.get();
        incidentService.recordActionResult(completed);
        return ResponseEntity.ok(completed);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ProblemDetail> handleValidationFailure(IllegalArgumentException ex) {
        return ResponseEntity.badRequest()
                .body(ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, ex.getMessage()));
    }
}
