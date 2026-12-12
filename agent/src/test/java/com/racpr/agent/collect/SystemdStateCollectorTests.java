package com.racpr.agent.collect;

import com.racpr.agent.os.CommandOutput;
import com.racpr.agent.os.FakeCommandRunner;
import com.racpr.common.model.ActiveState;
import com.racpr.common.model.ServiceStatus;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SystemdStateCollectorTests {

    private static final Instant FIXED_NOW = Instant.parse("2026-12-06T12:30:00Z");
    private static final Clock FIXED_CLOCK = Clock.fixed(FIXED_NOW, ZoneOffset.UTC);

    private final FakeCommandRunner commandRunner = new FakeCommandRunner();
    private final ServiceWhitelist whitelist = new ServiceWhitelist(Set.of("apache2", "mysql"));
    private final SystemdStateCollector collector = new SystemdStateCollector(commandRunner, whitelist, FIXED_CLOCK);

    @Test
    void parsesActiveServiceOutputAndUsesExpectedCommand() {
        commandRunner.respondWith(new CommandOutput(
                0,
                "LoadState=loaded\nActiveState=active\nSubState=running\nNRestarts=0\n",
                "",
                false));

        ServiceStatus status = collector.collect("apache2");

        assertEquals("apache2", status.serviceName());
        assertEquals(ActiveState.ACTIVE, status.activeState());
        assertEquals("running", status.subState());
        assertEquals(0, status.restartCount());
        assertEquals(FIXED_NOW, status.observedAt());

        assertEquals(1, commandRunner.invocations().size());
        assertEquals(
                List.of("systemctl", "show", "apache2", "--property=LoadState,ActiveState,SubState,NRestarts,MemoryCurrent"),
                commandRunner.invocations().getFirst().args());
    }

    @Test
    void parsesFailedServiceOutput() {
        commandRunner.respondWith(new CommandOutput(
                0,
                "LoadState=loaded\nActiveState=failed\nSubState=failed\nNRestarts=3\n",
                "",
                false));

        ServiceStatus status = collector.collect("mysql");

        assertEquals(ActiveState.FAILED, status.activeState());
        assertEquals("failed", status.subState());
        assertEquals(3, status.restartCount());
        assertEquals(FIXED_NOW, status.observedAt());
    }

    @Test
    void parsesInactiveServiceOutput() {
        commandRunner.respondWith(new CommandOutput(
                0,
                "LoadState=loaded\nActiveState=inactive\nSubState=dead\nNRestarts=1\n",
                "",
                false));

        ServiceStatus status = collector.collect("mysql");

        assertEquals(ActiveState.INACTIVE, status.activeState());
        assertEquals("dead", status.subState());
        assertEquals(1, status.restartCount());
    }

    @Test
    void returnsUnknownWhenLoadStateIsNotFoundEvenIfActiveStateIsInactive() {
        commandRunner.respondWith(new CommandOutput(
                0,
                "LoadState=not-found\nActiveState=inactive\nSubState=dead\nNRestarts=0\n",
                "",
                false));

        ServiceStatus status = collector.collect("mysql");

        assertEquals(ActiveState.UNKNOWN, status.activeState());
        assertEquals("not-found", status.subState());
        assertEquals(0, status.restartCount());
        assertEquals(FIXED_NOW, status.observedAt());
    }

    @Test
    void returnsUnknownWhenLoadStateIsMasked() {
        commandRunner.respondWith(new CommandOutput(
                0,
                "LoadState=masked\nActiveState=inactive\nSubState=dead\nNRestarts=0\n",
                "",
                false));

        ServiceStatus status = collector.collect("mysql");

        assertEquals(ActiveState.UNKNOWN, status.activeState());
        assertEquals("masked", status.subState());
        assertEquals(0, status.restartCount());
    }

    @Test
    void returnsUnknownWhenLoadStateIsError() {
        commandRunner.respondWith(new CommandOutput(
                0,
                "LoadState=error\nActiveState=inactive\nSubState=dead\nNRestarts=0\n",
                "",
                false));

        ServiceStatus status = collector.collect("mysql");

        assertEquals(ActiveState.UNKNOWN, status.activeState());
        assertEquals("error", status.subState());
        assertEquals(0, status.restartCount());
    }

    @Test
    void defaultsRestartCountToZeroWhenNRestartsMissing() {
        commandRunner.respondWith(new CommandOutput(
                0,
                "ActiveState=active\nSubState=running\n",
                "",
                false));

        ServiceStatus status = collector.collect("apache2");

        assertEquals(ActiveState.ACTIVE, status.activeState());
        assertEquals("running", status.subState());
        assertEquals(0, status.restartCount());
    }

    @Test
    void returnsUnknownForGarbageOutput() {
        commandRunner.respondWith(new CommandOutput(
                0,
                "completely unparsable garbage output\nno equals here\n",
                "",
                false));

        ServiceStatus status = collector.collect("mysql");

        assertEquals("mysql", status.serviceName());
        assertEquals(ActiveState.UNKNOWN, status.activeState());
        assertEquals("unknown", status.subState());
        assertEquals(0, status.restartCount());
        assertEquals(FIXED_NOW, status.observedAt());
    }

    @Test
    void returnsUnknownForUnrecognizedActiveStateValue() {
        commandRunner.respondWith(new CommandOutput(
                0,
                "ActiveState=mystery\nSubState=weird\nNRestarts=abc\n",
                "",
                false));

        ServiceStatus status = collector.collect("mysql");

        assertEquals(ActiveState.UNKNOWN, status.activeState());
        assertEquals("weird", status.subState());
        assertEquals(0, status.restartCount());
    }

    @Test
    void returnsUnknownOnNonZeroExitCode() {
        commandRunner.respondWith(new CommandOutput(
                1,
                "ActiveState=active\nSubState=running\nNRestarts=0\n",
                "Failed to connect to bus",
                false));

        ServiceStatus status = collector.collect("mysql");

        assertEquals(ActiveState.UNKNOWN, status.activeState());
        assertEquals("unknown", status.subState());
        assertEquals(0, status.restartCount());
    }

    @Test
    void returnsUnknownOnTimeout() {
        commandRunner.respondWith(new CommandOutput(
                -1,
                "ActiveState=active\n",
                "",
                true));

        ServiceStatus status = collector.collect("mysql");

        assertEquals(ActiveState.UNKNOWN, status.activeState());
        assertEquals("unknown", status.subState());
        assertEquals(0, status.restartCount());
    }

    @Test
    void rejectsNonWhitelistedServiceBeforeBuildingCommand() {
        assertThrows(IllegalArgumentException.class, () -> collector.collect("nginx"));
        assertThrows(IllegalArgumentException.class, () -> collector.collect("mysql; rm -rf /"));
        assertThrows(IllegalArgumentException.class, () -> collector.collect("$(id)"));
        assertThrows(IllegalArgumentException.class, () -> collector.collect("a b"));
        assertTrue(commandRunner.invocations().isEmpty());
    }

    @Test
    void parsesMemoryCurrentRealValueAndTreatsSentinelOrMissingAsNull() {
        commandRunner.respondWith(new CommandOutput(
                0,
                "LoadState=loaded\nActiveState=active\nSubState=running\nNRestarts=0\nMemoryCurrent=134217728\n",
                "",
                false));
        assertEquals(134_217_728L, collector.collect("apache2").memoryBytes());

        commandRunner.respondWith(new CommandOutput(
                0,
                "LoadState=loaded\nActiveState=active\nSubState=running\nNRestarts=0\nMemoryCurrent=[not set]\n",
                "",
                false));
        assertNull(collector.collect("apache2").memoryBytes());

        commandRunner.respondWith(new CommandOutput(
                0,
                "LoadState=loaded\nActiveState=active\nSubState=running\nNRestarts=0\nMemoryCurrent=18446744073709551615\n",
                "",
                false));
        assertNull(collector.collect("apache2").memoryBytes());

        commandRunner.respondWith(new CommandOutput(
                0,
                "LoadState=loaded\nActiveState=active\nSubState=running\nNRestarts=0\n",
                "",
                false));
        assertNull(collector.collect("apache2").memoryBytes());
    }
}
