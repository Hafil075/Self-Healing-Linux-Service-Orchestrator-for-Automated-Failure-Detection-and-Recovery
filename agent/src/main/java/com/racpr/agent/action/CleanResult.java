package com.racpr.agent.action;

import java.util.List;
import java.util.Objects;

/**
 * Outcome of cleaning old matching regular files inside one configured directory.
 */
public record CleanResult(
        int deleted,
        int skippedRecent,
        int skippedNotRegular,
        int skippedNoMatch,
        long bytesFreed,
        List<String> sampleNames,
        boolean success,
        String errorMessage) {

    public CleanResult {
        if (deleted < 0 || skippedRecent < 0 || skippedNotRegular < 0 || skippedNoMatch < 0 || bytesFreed < 0) {
            throw new IllegalArgumentException("CleanResult counts and bytesFreed must not be negative");
        }
        Objects.requireNonNull(sampleNames, "sampleNames must not be null");
        sampleNames = List.copyOf(sampleNames);
    }

    public CleanResult(
            int deleted,
            int skippedRecent,
            int skippedNotRegular,
            int skippedNoMatch,
            long bytesFreed,
            List<String> sampleNames) {
        this(deleted, skippedRecent, skippedNotRegular, skippedNoMatch, bytesFreed, sampleNames, true, null);
    }

    public static CleanResult success(
            int deleted,
            int skippedRecent,
            int skippedNotRegular,
            int skippedNoMatch,
            long bytesFreed,
            List<String> sampleNames) {
        return new CleanResult(
                deleted, skippedRecent, skippedNotRegular, skippedNoMatch, bytesFreed, sampleNames, true, null);
    }

    public static CleanResult failure(String errorMessage) {
        String message = (errorMessage == null || errorMessage.isBlank()) ? "clean path failed" : errorMessage;
        return new CleanResult(0, 0, 0, 0, 0L, List.of(), false, message);
    }
}
