package com.racpr.agent.action;

import com.racpr.agent.collect.ServiceWhitelist;
import com.racpr.agent.os.FakeCommandRunner;
import com.racpr.common.model.ActionCommand;
import com.racpr.common.model.ActionResult;
import com.racpr.common.model.ActionType;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CleanPathExecutorTests {

    private static final Instant FIXED_NOW = Instant.parse("2026-12-12T14:30:00Z");
    private static final Clock FIXED_CLOCK = Clock.fixed(FIXED_NOW, ZoneOffset.UTC);

    private final FakeCommandRunner commandRunner = new FakeCommandRunner();
    private final ServiceWhitelist serviceWhitelist = new ServiceWhitelist(Set.of("apache2", "mysql"));

    @Test
    void rejectsBlockedCasesWithoutEverInvokingPathCleaner() {
        AtomicInteger calls = new AtomicInteger(0);
        PathCleaner fakeCleaner = (service, dryRun) -> {
            calls.incrementAndGet();
            return CleanResult.success(1, 0, 0, 0, 100L, List.of("a.log"));
        };

        // 1. Non-whitelisted action type
        WhitelistedActionExecutor noCleanAction = new WhitelistedActionExecutor(
                "vm-1",
                serviceWhitelist,
                new ActionWhitelist(Set.of(ActionType.START_SERVICE)),
                commandRunner,
                null,
                List.of(),
                fakeCleaner,
                Map.of("apache2", "/var/log/apache2"),
                FIXED_CLOCK,
                false,
                100);
        assertFalse(noCleanAction.execute(
                new ActionCommand("a1", "vm-1", ActionType.CLEAN_PATH, "apache2", Duration.ofSeconds(10))).success());
        assertEquals(0, calls.get());

        // 2. Wrong host, unknown service, hostile targetService, missing clean-paths entry
        WhitelistedActionExecutor executor = new WhitelistedActionExecutor(
                "vm-1",
                serviceWhitelist,
                new ActionWhitelist(Set.of(ActionType.CLEAN_PATH)),
                commandRunner,
                null,
                List.of(),
                fakeCleaner,
                Map.of("apache2", "/var/log/apache2"),
                FIXED_CLOCK,
                false,
                100);

        assertFalse(executor.execute(
                new ActionCommand("a2", "other-host", ActionType.CLEAN_PATH, "apache2", Duration.ofSeconds(10)))
                .success());
        assertFalse(executor.execute(
                new ActionCommand("a3", "vm-1", ActionType.CLEAN_PATH, "nginx", Duration.ofSeconds(10)))
                .success());
        assertFalse(executor.execute(
                new ActionCommand("a4", "vm-1", ActionType.CLEAN_PATH, "../../etc", Duration.ofSeconds(10)))
                .success());
        assertFalse(executor.execute(
                new ActionCommand("a5", "vm-1", ActionType.CLEAN_PATH, "mysql", Duration.ofSeconds(10)))
                .success());
        assertEquals(0, calls.get());
        assertTrue(commandRunner.invocations().isEmpty());
    }

    @Test
    void executesCleanPathFormatsSummaryEnforcesIdempotencyAndSupportsDryRun() {
        AtomicInteger calls = new AtomicInteger(0);
        AtomicBoolean sawDryRun = new AtomicBoolean(false);
        PathCleaner fakeCleaner = (service, dryRun) -> {
            calls.incrementAndGet();
            sawDryRun.set(dryRun);
            return CleanResult.success(12, 3, 0, 1, 48L * 1024L * 1024L, List.of("access.log"));
        };

        WhitelistedActionExecutor executor = new WhitelistedActionExecutor(
                "vm-1",
                serviceWhitelist,
                new ActionWhitelist(Set.of(ActionType.CLEAN_PATH)),
                commandRunner,
                null,
                List.of(),
                fakeCleaner,
                Map.of("apache2", "/var/log/apache2"),
                FIXED_CLOCK,
                false,
                100);

        ActionCommand cmd = new ActionCommand("act-clean-1", "vm-1", ActionType.CLEAN_PATH, "apache2", Duration.ofSeconds(15));
        ActionResult first = executor.execute(cmd);
        ActionResult duplicate = executor.execute(cmd);

        assertTrue(first.success());
        assertFalse(sawDryRun.get());
        assertEquals("deleted 12 files, freed 48 MiB, kept 3 (recent)", first.summary());
        assertEquals(first, duplicate);
        assertEquals(1, calls.get());

        WhitelistedActionExecutor dryExecutor = new WhitelistedActionExecutor(
                "vm-1",
                serviceWhitelist,
                new ActionWhitelist(Set.of(ActionType.CLEAN_PATH)),
                commandRunner,
                null,
                List.of(),
                fakeCleaner,
                Map.of("apache2", "/var/log/apache2"),
                FIXED_CLOCK,
                true,
                100);

        ActionResult dryResult = dryExecutor.execute(
                new ActionCommand("act-clean-dry", "vm-1", ActionType.CLEAN_PATH, "apache2", Duration.ofSeconds(15)));
        assertTrue(dryResult.success());
        assertTrue(sawDryRun.get());
        assertTrue(dryResult.summary().startsWith("DRY-RUN"), dryResult.summary());
    }

    @Test
    void propagatesPathCleanerFailureAsFailedActionResult() {
        PathCleaner failingCleaner = (service, dryRun) -> CleanResult.failure("symlinked directory refused");
        WhitelistedActionExecutor executor = new WhitelistedActionExecutor(
                "vm-1",
                serviceWhitelist,
                new ActionWhitelist(Set.of(ActionType.CLEAN_PATH)),
                commandRunner,
                null,
                List.of(),
                failingCleaner,
                Map.of("apache2", "/var/log/apache2"),
                FIXED_CLOCK,
                false,
                100);

        ActionResult result = executor.execute(
                new ActionCommand("act-fail", "vm-1", ActionType.CLEAN_PATH, "apache2", Duration.ofSeconds(15)));
        assertFalse(result.success());
        assertTrue(result.summary().contains("symlinked directory refused"));
    }
}
