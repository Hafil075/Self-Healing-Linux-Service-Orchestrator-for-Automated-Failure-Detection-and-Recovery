package com.racpr.controller.recovery;

import com.racpr.common.model.ActionCommand;
import com.racpr.common.model.ActionResult;

import java.time.Instant;
import java.util.Objects;

/**
 * Immutable snapshot of an approved action command and its dispatch/completion state.
 */
public record QueuedAction(
        ActionCommand command,
        QueuedActionStatus status,
        String incidentId,
        ActionResult result,
        Instant enqueuedAt,
        Instant dispatchedAt,
        Instant completedAt) {

    public QueuedAction {
        Objects.requireNonNull(command, "command must not be null");
        Objects.requireNonNull(status, "status must not be null");
        Objects.requireNonNull(enqueuedAt, "enqueuedAt must not be null");
    }

    public QueuedAction markDispatched(Instant at) {
        return new QueuedAction(
                command, QueuedActionStatus.DISPATCHED, incidentId, result, enqueuedAt, at, completedAt);
    }

    public QueuedAction markCompleted(ActionResult actionResult, Instant at) {
        return new QueuedAction(
                command, QueuedActionStatus.COMPLETED, incidentId, actionResult, enqueuedAt, dispatchedAt, at);
    }
}
