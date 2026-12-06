package com.racpr.controller.recovery;

import com.racpr.common.model.ActionCommand;
import com.racpr.common.model.ActionResult;
import com.racpr.common.model.ActionType;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InMemoryActionQueueTest {

    private static final Instant NOW = Instant.parse("2026-12-07T01:25:00Z");

    @Test
    void dispatchesPendingCommandsOnceAndTransitionsToCompletedOnResult() {
        InMemoryActionQueue queue = new InMemoryActionQueue(10, Clock.fixed(NOW, ZoneOffset.UTC));
        ActionCommand cmd = new ActionCommand(
                "act-1", "vm-1", ActionType.START_SERVICE, "mysql", Duration.ofSeconds(30));

        QueuedAction enqueued = queue.enqueue(cmd, "inc-1");
        assertEquals(QueuedActionStatus.PENDING, enqueued.status());
        assertTrue(queue.hasPendingForIncident("inc-1"));

        List<ActionCommand> firstPoll = queue.dispatchPendingForHost("vm-1");
        assertEquals(List.of(cmd), firstPoll);
        assertEquals(QueuedActionStatus.DISPATCHED, queue.findByActionId("act-1").orElseThrow().status());
        assertTrue(queue.hasPendingForIncident("inc-1"));

        List<ActionCommand> secondPoll = queue.dispatchPendingForHost("vm-1");
        assertTrue(secondPoll.isEmpty());

        ActionResult result = new ActionResult("act-1", true, "started", 120L, NOW.plusSeconds(5));
        QueuedAction completed = queue.recordResult(result).orElseThrow();
        assertEquals(QueuedActionStatus.COMPLETED, completed.status());
        assertEquals(result, completed.result());
        assertFalse(queue.hasPendingForIncident("inc-1"));

        assertEquals(Optional.empty(),
                queue.recordResult(new ActionResult("unknown", false, "nope", 10L, NOW)));
    }
}
