package com.racpr.agent.action;

/**
 * Cleans eligible old files in the configured directory for a managed service.
 */
public interface PathCleaner {

    CleanResult clean(String service, boolean dryRun);
}
