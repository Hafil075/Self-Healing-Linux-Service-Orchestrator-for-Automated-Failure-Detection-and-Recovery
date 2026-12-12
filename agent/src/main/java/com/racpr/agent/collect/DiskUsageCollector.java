package com.racpr.agent.collect;

import com.racpr.common.model.DiskUsage;

import java.util.List;

/**
 * Collects filesystem disk usage measurements for configured host paths.
 */
public interface DiskUsageCollector {

    List<DiskUsage> collect();
}
