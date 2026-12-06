package com.racpr.agent.scheduler;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.Objects;

@Component
@ConditionalOnProperty(name = "agent.scheduling.enabled", havingValue = "true", matchIfMissing = true)
public class TelemetryScheduler {

    private final CollectionCycle collectionCycle;

    public TelemetryScheduler(CollectionCycle collectionCycle) {
        this.collectionCycle = Objects.requireNonNull(collectionCycle, "collectionCycle must not be null");
    }

    @Scheduled(fixedDelayString = "${agent.collect-interval-seconds:10}000")
    public void collectAndReport() {
        collectionCycle.runOnce();
    }
}
