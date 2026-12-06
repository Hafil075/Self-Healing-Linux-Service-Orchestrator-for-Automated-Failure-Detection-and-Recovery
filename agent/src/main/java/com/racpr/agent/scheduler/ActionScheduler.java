package com.racpr.agent.scheduler;

import com.racpr.agent.action.ActionPoller;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.Objects;

@Component
@ConditionalOnProperty(name = "agent.scheduling.enabled", havingValue = "true", matchIfMissing = true)
public class ActionScheduler {

    private final ActionPoller actionPoller;

    public ActionScheduler(ActionPoller actionPoller) {
        this.actionPoller = Objects.requireNonNull(actionPoller, "actionPoller must not be null");
    }

    @Scheduled(fixedDelayString = "${agent.poll-interval-seconds:5}000")
    public void pollAndExecute() {
        actionPoller.pollOnce();
    }
}
