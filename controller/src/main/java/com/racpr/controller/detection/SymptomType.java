package com.racpr.controller.detection;

/**
 * Categories of abnormal observations detected from telemetry snapshots.
 */
public enum SymptomType {
    HEALTH_CHECK_UNHEALTHY,
    SERVICE_FAILED,
    SERVICE_INACTIVE,
    RESTART_COUNT_INCREASED,
    DISK_PRESSURE
}
