package com.racpr.controller.dependency;

/**
 * Per-service policy for {@code RESTART_SERVICE} actions.
 */
public enum RestartMode {
    AUTO,
    APPROVAL,
    NEVER
}
