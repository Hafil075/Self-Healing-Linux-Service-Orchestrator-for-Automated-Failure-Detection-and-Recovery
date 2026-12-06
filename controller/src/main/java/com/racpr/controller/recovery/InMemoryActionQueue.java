package com.racpr.controller.recovery;

import com.racpr.common.model.ActionCommand;
import com.racpr.common.model.ActionResult;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Thread-safe, bounded in-memory {@link ActionQueue}.
 */
@Component
public class InMemoryActionQueue implements ActionQueue {

    public static final int DEFAULT_MAX_ACTIONS = 1000;

    private final int maxActions;
    private final Clock clock;
    private final Map<String, QueuedAction> actionsById = new LinkedHashMap<>();

    public InMemoryActionQueue() {
        this(DEFAULT_MAX_ACTIONS, Clock.systemUTC());
    }

    @Autowired
    public InMemoryActionQueue(
            @Value("${racpr.recovery.max-queued-actions:1000}") int maxActions,
            Clock clock) {
        if (maxActions <= 0) {
            throw new IllegalArgumentException("maxActions must be positive");
        }
        this.maxActions = maxActions;
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    @Override
    public synchronized QueuedAction enqueue(ActionCommand command, String incidentId) {
        Objects.requireNonNull(command, "command must not be null");
        if (actionsById.containsKey(command.actionId())) {
            throw new IllegalArgumentException("Duplicate actionId: " + command.actionId());
        }
        if (actionsById.size() >= maxActions) {
            evictOldestCompletedOrFirst();
        }
        QueuedAction queued = new QueuedAction(
                command,
                QueuedActionStatus.PENDING,
                incidentId,
                null,
                clock.instant(),
                null,
                null);
        actionsById.put(command.actionId(), queued);
        return queued;
    }

    @Override
    public synchronized List<ActionCommand> dispatchPendingForHost(String hostId) {
        if (hostId == null || hostId.isBlank()) {
            return List.of();
        }
        Instant now = clock.instant();
        List<ActionCommand> dispatched = new ArrayList<>();
        for (Map.Entry<String, QueuedAction> entry : actionsById.entrySet()) {
            QueuedAction item = entry.getValue();
            if (hostId.equals(item.command().hostId()) && item.status() == QueuedActionStatus.PENDING) {
                entry.setValue(item.markDispatched(now));
                dispatched.add(item.command());
            }
        }
        return List.copyOf(dispatched);
    }

    @Override
    public synchronized Optional<QueuedAction> recordResult(ActionResult result) {
        Objects.requireNonNull(result, "result must not be null");
        QueuedAction existing = actionsById.get(result.actionId());
        if (existing == null) {
            return Optional.empty();
        }
        QueuedAction completed = existing.markCompleted(result, clock.instant());
        actionsById.put(result.actionId(), completed);
        return Optional.of(completed);
    }

    @Override
    public synchronized Optional<QueuedAction> findByActionId(String actionId) {
        if (actionId == null || actionId.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(actionsById.get(actionId));
    }

    @Override
    public synchronized List<QueuedAction> findByHost(String hostId) {
        if (hostId == null || hostId.isBlank()) {
            return List.of();
        }
        List<QueuedAction> result = new ArrayList<>();
        for (QueuedAction item : actionsById.values()) {
            if (hostId.equals(item.command().hostId())) {
                result.add(item);
            }
        }
        return List.copyOf(result);
    }

    @Override
    public synchronized List<QueuedAction> findAll() {
        return List.copyOf(actionsById.values());
    }

    @Override
    public synchronized boolean hasPendingForIncident(String incidentId) {
        if (incidentId == null || incidentId.isBlank()) {
            return false;
        }
        for (QueuedAction item : actionsById.values()) {
            if (incidentId.equals(item.incidentId())
                    && (item.status() == QueuedActionStatus.PENDING
                            || item.status() == QueuedActionStatus.DISPATCHED)) {
                return true;
            }
        }
        return false;
    }

    private void evictOldestCompletedOrFirst() {
        Iterator<Map.Entry<String, QueuedAction>> it = actionsById.entrySet().iterator();
        while (it.hasNext()) {
            if (it.next().getValue().status() == QueuedActionStatus.COMPLETED) {
                it.remove();
                return;
            }
        }
        Iterator<Map.Entry<String, QueuedAction>> fallback = actionsById.entrySet().iterator();
        if (fallback.hasNext()) {
            fallback.next();
            fallback.remove();
        }
    }
}
