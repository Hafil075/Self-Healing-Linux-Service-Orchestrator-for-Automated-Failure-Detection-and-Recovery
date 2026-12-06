package com.racpr.controller.diagnosis;

/**
 * Confidence level attached to a root-cause diagnosis.
 */
public enum Confidence {
    HIGH,
    MEDIUM,
    LOW;

    /**
     * Reduces confidence by one level when supporting telemetry is incomplete.
     */
    public Confidence reduceOneLevel() {
        return switch (this) {
            case HIGH -> MEDIUM;
            case MEDIUM, LOW -> LOW;
        };
    }
}
