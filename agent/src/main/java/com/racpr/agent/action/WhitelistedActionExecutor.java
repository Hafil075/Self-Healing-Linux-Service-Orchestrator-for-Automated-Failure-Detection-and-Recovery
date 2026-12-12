package com.racpr.agent.action;

import com.racpr.agent.collect.HealthChecker;
import com.racpr.agent.collect.HealthTarget;
import com.racpr.agent.collect.ServiceWhitelist;
import com.racpr.agent.os.CommandOutput;
import com.racpr.agent.os.CommandRunner;
import com.racpr.common.model.ActionCommand;
import com.racpr.common.model.ActionResult;
import com.racpr.common.model.ActionType;
import com.racpr.common.model.HealthCheckResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/**
 * Executes controller-approved, whitelisted recovery actions.
 * Rejects wrong host, unwhitelisted actions/services, and returns cached results for duplicate action IDs.
 */
public class WhitelistedActionExecutor implements ActionExecutor {

    public static final int DEFAULT_MAX_RECENT_ACTIONS = 1000;

    private static final Logger log = LoggerFactory.getLogger(WhitelistedActionExecutor.class);

    private final String hostId;
    private final ServiceWhitelist serviceWhitelist;
    private final ActionWhitelist actionWhitelist;
    private final CommandRunner commandRunner;
    private final HealthChecker healthChecker;
    private final List<HealthTarget> healthTargets;
    private final Clock clock;
    private final boolean dryRun;
    private final int maxRecentActions;
    private final Map<String, ActionResult> recentResults;

    public WhitelistedActionExecutor(
            String hostId,
            ServiceWhitelist serviceWhitelist,
            ActionWhitelist actionWhitelist,
            CommandRunner commandRunner,
            Clock clock,
            boolean dryRun) {
        this(hostId, serviceWhitelist, actionWhitelist, commandRunner, null, List.of(),
                clock, dryRun, DEFAULT_MAX_RECENT_ACTIONS);
    }

    public WhitelistedActionExecutor(
            String hostId,
            ServiceWhitelist serviceWhitelist,
            ActionWhitelist actionWhitelist,
            CommandRunner commandRunner,
            HealthChecker healthChecker,
            List<HealthTarget> healthTargets,
            Clock clock,
            boolean dryRun,
            int maxRecentActions) {
        if (hostId == null || hostId.isBlank()) {
            throw new IllegalArgumentException("hostId must not be blank");
        }
        if (maxRecentActions <= 0) {
            throw new IllegalArgumentException("maxRecentActions must be positive");
        }
        this.hostId = hostId;
        this.serviceWhitelist = Objects.requireNonNull(serviceWhitelist, "serviceWhitelist must not be null");
        this.actionWhitelist = Objects.requireNonNull(actionWhitelist, "actionWhitelist must not be null");
        this.commandRunner = Objects.requireNonNull(commandRunner, "commandRunner must not be null");
        this.healthChecker = healthChecker;
        this.healthTargets = healthTargets != null ? List.copyOf(healthTargets) : List.of();
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.dryRun = dryRun;
        this.maxRecentActions = maxRecentActions;
        this.recentResults = new LinkedHashMap<>(16, 0.75f, false) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, ActionResult> eldest) {
                return size() > WhitelistedActionExecutor.this.maxRecentActions;
            }
        };
    }

    @Override
    public ActionResult execute(ActionCommand command) {
        Objects.requireNonNull(command, "command must not be null");

        if (!hostId.equals(command.hostId())) {
            return rejected(command, "Host ID mismatch: expected " + hostId + ", got " + command.hostId());
        }
        if (!actionWhitelist.isAllowed(command.type())) {
            return rejected(command, "Action type is not whitelisted: " + command.type());
        }
        if (command.type() != ActionType.WAIT && !serviceWhitelist.isAllowed(command.targetService())) {
            return rejected(command, "Target service is not whitelisted: " + command.targetService());
        }

        ActionResult existing = getRecentResult(command.actionId());
        if (existing != null) {
            log.info("actionId={} args=[] outcome=DUPLICATE_IGNORED", command.actionId());
            return existing;
        }

        ActionResult result = switch (command.type()) {
            case WAIT -> executeWait(command);
            case DEEP_HEALTH_CHECK -> executeDeepHealthCheck(command);
            case START_SERVICE, RESTART_SERVICE -> executeSystemctl(command);
            case CLEAN_PATH -> rejected(command, "CLEAN_PATH executor is not implemented yet");
        };

        recordRecentResult(command.actionId(), result);
        return result;
    }

    private ActionResult executeWait(ActionCommand command) {
        if (dryRun) {
            log.info("actionId={} args=[] outcome=DRY-RUN would execute: WAIT", command.actionId());
            return new ActionResult(command.actionId(), true, "DRY-RUN: would execute WAIT", 0L, clock.instant());
        }
        log.info("actionId={} args=[] outcome=SUCCESS", command.actionId());
        return new ActionResult(command.actionId(), true, "WAIT completed", 0L, clock.instant());
    }

    private ActionResult executeDeepHealthCheck(ActionCommand command) {
        if (dryRun) {
            log.info("actionId={} args=[] outcome=DRY-RUN would execute: DEEP_HEALTH_CHECK for {}",
                    command.actionId(), command.targetService());
            return new ActionResult(
                    command.actionId(),
                    true,
                    "DRY-RUN: would execute DEEP_HEALTH_CHECK for " + command.targetService(),
                    0L,
                    clock.instant());
        }

        if (healthChecker != null) {
            Optional<HealthTarget> target = healthTargets.stream()
                    .filter(t -> t.name().equals(command.targetService()))
                    .findFirst();
            if (target.isPresent()) {
                HealthCheckResult hc = healthChecker.check(target.get());
                String summary = hc.healthy()
                        ? "DEEP_HEALTH_CHECK healthy for " + target.get().name()
                        : "DEEP_HEALTH_CHECK unhealthy for " + target.get().name() + ": " + hc.errorMessage();
                log.info("actionId={} args=[] outcome={}", command.actionId(), hc.healthy());
                return new ActionResult(command.actionId(), hc.healthy(), summary, hc.latencyMs(), clock.instant());
            }
        }

        log.info("actionId={} args=[] outcome=SUCCESS", command.actionId());
        return new ActionResult(
                command.actionId(),
                true,
                "DEEP_HEALTH_CHECK completed for " + command.targetService(),
                0L,
                clock.instant());
    }

    private ActionResult executeSystemctl(ActionCommand command) {
        List<String> args = buildCommand(command);
        if (dryRun) {
            String cmdString = String.join(" ", args);
            log.info("actionId={} args={} outcome=DRY-RUN would execute: {}", command.actionId(), args, cmdString);
            return new ActionResult(
                    command.actionId(),
                    true,
                    "DRY-RUN: would execute " + cmdString,
                    0L,
                    clock.instant());
        }

        long startNanos = System.nanoTime();
        CommandOutput output = commandRunner.run(args, command.timeout());
        long durationMs = Math.max(0L, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos));

        boolean success = output != null && !output.timedOut() && output.exitCode() == 0;
        String summary = buildSummary(command, output, success);

        log.info("actionId={} args={} outcome={} durationMs={}",
                command.actionId(), args, success ? "SUCCESS" : "FAILURE", durationMs);

        return new ActionResult(command.actionId(), success, summary, durationMs, clock.instant());
    }

    private synchronized ActionResult getRecentResult(String actionId) {
        return recentResults.get(actionId);
    }

    private synchronized void recordRecentResult(String actionId, ActionResult result) {
        recentResults.put(actionId, result);
    }

    private static List<String> buildCommand(ActionCommand command) {
        String verb = switch (command.type()) {
            case START_SERVICE -> "start";
            case RESTART_SERVICE -> "restart";
            default -> throw new IllegalStateException("Unexpected systemctl action type: " + command.type());
        };
        return List.of("systemctl", verb, command.targetService());
    }

    private ActionResult rejected(ActionCommand command, String reason) {
        log.warn("actionId={} args=[] outcome=REJECTED reason={}", command.actionId(), reason);
        return new ActionResult(command.actionId(), false, reason, 0L, clock.instant());
    }

    private static String buildSummary(ActionCommand command, CommandOutput output, boolean success) {
        if (success) {
            return command.type() + " succeeded for " + command.targetService();
        }
        if (output == null) {
            return command.type() + " failed for " + command.targetService() + ": null command output";
        }
        if (output.timedOut()) {
            return command.type() + " timed out for " + command.targetService();
        }
        String err = output.stderr() != null ? output.stderr().trim() : "";
        return command.type() + " failed for " + command.targetService()
                + " with exitCode=" + output.exitCode()
                + (err.isEmpty() ? "" : ": " + err);
    }
}
