package com.racpr.controller.diagnosis;

/**
 * Classification of diagnosed failure modes supported by RACPR.
 */
public enum FailureClass {
    CRASH,
    DEPENDENCY_DOWN,
    HANG,
    DISK_PRESSURE,
    UNKNOWN
}
