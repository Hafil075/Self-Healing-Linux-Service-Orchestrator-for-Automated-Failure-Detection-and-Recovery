package com.racpr.agent.action;

import com.racpr.agent.collect.HealthChecker;
import com.racpr.agent.collect.HealthTarget;
import com.racpr.agent.collect.ServiceWhitelist;
import com.racpr.agent.os.CommandOutput;
import com.racpr.agent.os.FakeCommandRunner;
import com.racpr.common.model.ActionCommand;
import com.racpr.common.model.ActionResult;
import com.racpr.common.model.ActionType;
import com.racpr.common.model.HealthCheckResult;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WhitelistedActionExecutorTests {

    private static final Instant FIXED_NOW = Instant.parse("2026-12-06T15:30:00Z");
    private static final Clock FIXED_CLOCK = Clock.fixed(FIXED_NOW, ZoneOffset.UTC);

    private final FakeCommandRunner commandRunner = new FakeCommandRunner();
    private final ServiceWhitelist serviceWhitelist = new ServiceWhitelist(Set.of("apache2", "mysql", "website"));
    private final ActionWhitelist actionWhitelist = new ActionWhitelist(
            Set.of(ActionType.START_SERVICE, ActionType.RESTART_SERVICE));

    @Test
    void executesStartServiceWithExpectedArgsAndTimeout() {
        WhitelistedActionExecutor executor = newExecutor(false);
        Duration timeout = Duration.ofSeconds(12);
        commandRunner.respondWith(new CommandOutput(0, "", "", false));

        ActionResult result = executor.execute(
                new ActionCommand("act-1", "vm-1", ActionType.START_SERVICE, "mysql", timeout));

        assertTrue(result.success());
        assertEquals("act-1", result.actionId());
        assertEquals(FIXED_NOW, result.finishedAt());
        assertEquals(1, commandRunner.invocations().size());
        assertEquals(List.of("systemctl", "start", "mysql"), commandRunner.invocations().getFirst().args());
        assertEquals(timeout, commandRunner.invocations().getFirst().timeout());
    }

    @Test
    void executesRestartServiceWithExpectedArgsAndTimeout() {
        WhitelistedActionExecutor executor = newExecutor(false);
        Duration timeout = Duration.ofSeconds(20);
        commandRunner.respondWith(new CommandOutput(0, "", "", false));

        ActionResult result = executor.execute(
                new ActionCommand("act-2", "vm-1", ActionType.RESTART_SERVICE, "apache2", timeout));

        assertTrue(result.success());
        assertEquals(1, commandRunner.invocations().size());
        assertEquals(List.of("systemctl", "restart", "apache2"), commandRunner.invocations().getFirst().args());
        assertEquals(timeout, commandRunner.invocations().getFirst().timeout());
    }

    @Test
    void rejectsWrongHostWithoutRunningCommand() {
        WhitelistedActionExecutor executor = newExecutor(false);

        ActionResult result = executor.execute(
                new ActionCommand("act-3", "vm-other", ActionType.START_SERVICE, "mysql", Duration.ofSeconds(10)));

        assertFalse(result.success());
        assertTrue(commandRunner.invocations().isEmpty());
    }

    @Test
    void rejectsNonWhitelistedServiceWithoutRunningCommand() {
        WhitelistedActionExecutor executor = newExecutor(false);

        ActionResult injectionResult = executor.execute(
                new ActionCommand("act-4", "vm-1", ActionType.START_SERVICE, "mysql; rm -rf /", Duration.ofSeconds(10)));
        ActionResult unlistedResult = executor.execute(
                new ActionCommand("act-5", "vm-1", ActionType.RESTART_SERVICE, "nginx", Duration.ofSeconds(10)));

        assertFalse(injectionResult.success());
        assertFalse(unlistedResult.success());
        assertTrue(commandRunner.invocations().isEmpty());
    }

    @Test
    void rejectsNonWhitelistedActionTypeWithoutRunningCommand() {
        WhitelistedActionExecutor executor = newExecutor(false);

        ActionResult waitResult = executor.execute(
                new ActionCommand("act-6", "vm-1", ActionType.WAIT, null, Duration.ofSeconds(5)));
        ActionResult deepCheckResult = executor.execute(
                new ActionCommand("act-7", "vm-1", ActionType.DEEP_HEALTH_CHECK, "mysql", Duration.ofSeconds(5)));

        assertFalse(waitResult.success());
        assertFalse(deepCheckResult.success());
        assertTrue(commandRunner.invocations().isEmpty());
    }

    @Test
    void returnsEarlierResultForDuplicateActionIdWithoutRunningCommandAgain() {
        WhitelistedActionExecutor executor = newExecutor(false);
        commandRunner.respondWith(new CommandOutput(0, "", "", false));

        ActionCommand command = new ActionCommand(
                "act-dup", "vm-1", ActionType.START_SERVICE, "mysql", Duration.ofSeconds(10));

        ActionResult first = executor.execute(command);
        ActionResult second = executor.execute(command);

        assertTrue(first.success());
        assertEquals(first, second);
        assertEquals(1, commandRunner.invocations().size());
    }

    @Test
    void waitAndDeepHealthCheckRunNoOsCommand() {
        ActionWhitelist allActions = new ActionWhitelist(List.of(ActionType.values()));
        HealthChecker healthChecker = target -> new HealthCheckResult(
                target.name(), target.url(), 200, 15L, true, null, FIXED_NOW);
        WhitelistedActionExecutor executor = new WhitelistedActionExecutor(
                "vm-1",
                serviceWhitelist,
                allActions,
                commandRunner,
                healthChecker,
                List.of(new HealthTarget("website", "http://localhost/", 2000)),
                FIXED_CLOCK,
                false,
                10);

        ActionResult waitResult = executor.execute(
                new ActionCommand("act-w", "vm-1", ActionType.WAIT, null, Duration.ofSeconds(5)));
        ActionResult checkResult = executor.execute(
                new ActionCommand("act-d", "vm-1", ActionType.DEEP_HEALTH_CHECK, "website", Duration.ofSeconds(5)));

        assertTrue(waitResult.success());
        assertTrue(checkResult.success());
        assertEquals(15L, checkResult.durationMs());
        assertTrue(commandRunner.invocations().isEmpty());
    }

    @Test
    void dryRunSucceedsWithDryRunPrefixWithoutRunningCommand() {
        WhitelistedActionExecutor executor = newExecutor(true);

        ActionResult result = executor.execute(
                new ActionCommand("act-dry", "vm-1", ActionType.RESTART_SERVICE, "mysql", Duration.ofSeconds(10)));

        assertTrue(result.success());
        assertTrue(result.summary().startsWith("DRY-RUN"));
        assertTrue(commandRunner.invocations().isEmpty());
    }

    @Test
    void returnsFailureOnNonZeroExitCode() {
        WhitelistedActionExecutor executor = newExecutor(false);
        commandRunner.respondWith(new CommandOutput(5, "", "Unit not found", false));

        ActionResult result = executor.execute(
                new ActionCommand("act-fail", "vm-1", ActionType.START_SERVICE, "mysql", Duration.ofSeconds(10)));

        assertFalse(result.success());
        assertTrue(result.summary().contains("exitCode=5"));
        assertEquals(1, commandRunner.invocations().size());
    }

    @Test
    void returnsFailureOnTimeout() {
        WhitelistedActionExecutor executor = newExecutor(false);
        commandRunner.respondWith(new CommandOutput(-1, "", "", true));

        ActionResult result = executor.execute(
                new ActionCommand("act-timeout", "vm-1", ActionType.RESTART_SERVICE, "mysql", Duration.ofSeconds(10)));

        assertFalse(result.success());
        assertTrue(result.summary().toLowerCase().contains("timed out"));
        assertEquals(1, commandRunner.invocations().size());
    }

    private WhitelistedActionExecutor newExecutor(boolean dryRun) {
        return new WhitelistedActionExecutor(
                "vm-1",
                serviceWhitelist,
                actionWhitelist,
                commandRunner,
                FIXED_CLOCK,
                dryRun);
    }
}
