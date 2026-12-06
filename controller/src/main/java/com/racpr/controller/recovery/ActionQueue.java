package com.racpr.controller.recovery;

import com.racpr.common.model.ActionCommand;
import com.racpr.common.model.ActionResult;

import java.util.List;
import java.util.Optional;

/**
 * Queue holding controller-approved {@link ActionCommand}s for pull-based execution by agents.
 */
public interface ActionQueue {

    QueuedAction enqueue(ActionCommand command, String incidentId);

    /**
     * Returns all {@code PENDING} commands for {@code hostId} and marks them {@code DISPATCHED}.
     */
    List<ActionCommand> dispatchPendingForHost(String hostId);

    /**
     * Records an agent execution result and marks the action {@code COMPLETED}, if known.
     */
    Optional<QueuedAction> recordResult(ActionResult result);

    Optional<QueuedAction> findByActionId(String actionId);

    List<QueuedAction> findByHost(String hostId);

    List<QueuedAction> findAll();

    boolean hasPendingForIncident(String incidentId);
}
