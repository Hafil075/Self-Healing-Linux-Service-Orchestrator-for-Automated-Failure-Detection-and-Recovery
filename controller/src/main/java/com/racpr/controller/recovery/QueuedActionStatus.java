package com.racpr.controller.recovery;

/**
 * Lifecycle status of an {@link com.racpr.common.model.ActionCommand} held in {@link ActionQueue}.
 */
public enum QueuedActionStatus {
    PENDING,
    DISPATCHED,
    COMPLETED
}
