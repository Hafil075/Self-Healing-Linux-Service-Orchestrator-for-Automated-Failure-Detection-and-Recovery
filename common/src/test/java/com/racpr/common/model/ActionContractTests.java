package com.racpr.common.model;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ActionContractTests {

    @Test
    void constructsActionTypesCommandsAndResults() {
        Instant finishedAt = Instant.parse("2026-12-06T15:00:00Z");

        ActionCommand start = new ActionCommand(
                "act-1", "vm-1", ActionType.START_SERVICE, "mysql", Duration.ofSeconds(15));
        assertEquals("act-1", start.actionId());
        assertEquals("vm-1", start.hostId());
        assertEquals(ActionType.START_SERVICE, start.type());
        assertEquals("mysql", start.targetService());
        assertEquals(Duration.ofSeconds(15), start.timeout());

        ActionCommand wait = new ActionCommand(
                "act-2", "vm-1", ActionType.WAIT, null, Duration.ofSeconds(5));
        assertNull(wait.targetService());
        assertEquals(ActionType.WAIT, wait.type());

        ActionResult result = new ActionResult("act-1", true, "started mysql", 120L, finishedAt);
        assertEquals("act-1", result.actionId());
        assertTrue(result.success());
        assertEquals("started mysql", result.summary());
        assertEquals(120L, result.durationMs());
        assertEquals(finishedAt, result.finishedAt());
        assertEquals(5, ActionType.values().length);
    }

    @Test
    void rejectsInvalidActionCommandFields() {
        Duration validTimeout = Duration.ofSeconds(10);

        assertThrows(IllegalArgumentException.class, () ->
                new ActionCommand(null, "vm-1", ActionType.START_SERVICE, "mysql", validTimeout));
        assertThrows(IllegalArgumentException.class, () ->
                new ActionCommand("  ", "vm-1", ActionType.START_SERVICE, "mysql", validTimeout));
        assertThrows(IllegalArgumentException.class, () ->
                new ActionCommand("act-1", null, ActionType.START_SERVICE, "mysql", validTimeout));
        assertThrows(IllegalArgumentException.class, () ->
                new ActionCommand("act-1", "  ", ActionType.START_SERVICE, "mysql", validTimeout));
        assertThrows(IllegalArgumentException.class, () ->
                new ActionCommand("act-1", "vm-1", null, "mysql", validTimeout));
        assertThrows(IllegalArgumentException.class, () ->
                new ActionCommand("act-1", "vm-1", ActionType.RESTART_SERVICE, null, validTimeout));
        assertThrows(IllegalArgumentException.class, () ->
                new ActionCommand("act-1", "vm-1", ActionType.START_SERVICE, " ", validTimeout));
        assertThrows(IllegalArgumentException.class, () ->
                new ActionCommand("act-1", "vm-1", ActionType.START_SERVICE, "mysql", null));
        assertThrows(IllegalArgumentException.class, () ->
                new ActionCommand("act-1", "vm-1", ActionType.START_SERVICE, "mysql", Duration.ZERO));
        assertThrows(IllegalArgumentException.class, () ->
                new ActionCommand("act-1", "vm-1", ActionType.START_SERVICE, "mysql", Duration.ofSeconds(-1)));
    }

    @Test
    void rejectsInvalidActionResultFields() {
        Instant finishedAt = Instant.parse("2026-12-06T15:00:00Z");

        assertThrows(IllegalArgumentException.class, () ->
                new ActionResult(null, true, "ok", 10L, finishedAt));
        assertThrows(IllegalArgumentException.class, () ->
                new ActionResult(" ", true, "ok", 10L, finishedAt));
        assertThrows(IllegalArgumentException.class, () ->
                new ActionResult("act-1", true, "ok", -1L, finishedAt));
        assertThrows(IllegalArgumentException.class, () ->
                new ActionResult("act-1", true, "ok", 10L, null));
    }

    @Test
    void supportsRecordEquality() {
        Instant finishedAt = Instant.parse("2026-12-06T15:00:00Z");

        ActionCommand c1 = new ActionCommand("act-1", "vm-1", ActionType.START_SERVICE, "mysql", Duration.ofSeconds(10));
        ActionCommand c2 = new ActionCommand("act-1", "vm-1", ActionType.START_SERVICE, "mysql", Duration.ofSeconds(10));
        ActionCommand c3 = new ActionCommand("act-2", "vm-1", ActionType.START_SERVICE, "mysql", Duration.ofSeconds(10));
        assertEquals(c1, c2);
        assertEquals(c1.hashCode(), c2.hashCode());
        assertNotEquals(c1, c3);

        ActionResult r1 = new ActionResult("act-1", true, "ok", 50L, finishedAt);
        ActionResult r2 = new ActionResult("act-1", true, "ok", 50L, finishedAt);
        ActionResult r3 = new ActionResult("act-1", false, "failed", 50L, finishedAt);
        assertEquals(r1, r2);
        assertEquals(r1.hashCode(), r2.hashCode());
        assertNotEquals(r1, r3);
    }
}
