package com.racpr.agent.collect;

import com.racpr.agent.os.CommandOutput;
import com.racpr.agent.os.CommandRunner;
import com.racpr.common.model.ActiveState;
import com.racpr.common.model.ServiceStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Collects systemd service state via {@code systemctl show} for whitelisted services.
 */
public class SystemdStateCollector implements ServiceStateCollector {

    private static final Logger log = LoggerFactory.getLogger(SystemdStateCollector.class);
    private static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(5);
    private static final String UINT64_MAX = "18446744073709551615";

    private final CommandRunner commandRunner;
    private final ServiceWhitelist whitelist;
    private final Clock clock;
    private final Duration commandTimeout;

    public SystemdStateCollector(CommandRunner commandRunner, ServiceWhitelist whitelist, Clock clock) {
        this(commandRunner, whitelist, clock, DEFAULT_TIMEOUT);
    }

    public SystemdStateCollector(
            CommandRunner commandRunner,
            ServiceWhitelist whitelist,
            Clock clock,
            Duration commandTimeout) {
        this.commandRunner = Objects.requireNonNull(commandRunner, "commandRunner must not be null");
        this.whitelist = Objects.requireNonNull(whitelist, "whitelist must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.commandTimeout = Objects.requireNonNull(commandTimeout, "commandTimeout must not be null");
        if (commandTimeout.isNegative() || commandTimeout.isZero()) {
            throw new IllegalArgumentException("commandTimeout must be positive");
        }
    }

    @Override
    public ServiceStatus collect(String serviceName) {
        // Reject unwhitelisted or malformed names before building any command argument list.
        whitelist.requireAllowed(serviceName);

        List<String> args = List.of(
                "systemctl",
                "show",
                serviceName,
                "--property=LoadState,ActiveState,SubState,NRestarts,MemoryCurrent");

        Instant observedAt = clock.instant();
        CommandOutput output;
        try {
            output = commandRunner.run(args, commandTimeout);
        } catch (RuntimeException e) {
            log.warn("Failed to run systemctl for service {}: {}", serviceName, e.getMessage());
            return unknownStatus(serviceName, observedAt);
        }

        if (output == null || output.timedOut() || output.exitCode() != 0
                || output.stdout() == null || output.stdout().isBlank()) {
            return unknownStatus(serviceName, observedAt);
        }

        Map<String, String> properties = parseKeyValueLines(output.stdout());
        String loadState = properties.get("LoadState");
        if (loadState != null && !loadState.isBlank()) {
            String normalizedLoadState = loadState.trim().toLowerCase(Locale.ROOT);
            if ("not-found".equals(normalizedLoadState)
                    || "masked".equals(normalizedLoadState)
                    || "error".equals(normalizedLoadState)) {
                return new ServiceStatus(serviceName, ActiveState.UNKNOWN, normalizedLoadState, 0, observedAt);
            }
        }

        String rawActiveState = properties.get("ActiveState");
        if (rawActiveState == null || rawActiveState.isBlank()) {
            return unknownStatus(serviceName, observedAt);
        }

        ActiveState activeState = parseActiveState(rawActiveState);
        String subState = properties.getOrDefault("SubState", "unknown");
        if (subState.isBlank()) {
            subState = "unknown";
        }
        int restartCount = parseRestartCount(properties.get("NRestarts"));
        Long memoryBytes = parseMemoryBytes(properties.get("MemoryCurrent"));

        return new ServiceStatus(serviceName, activeState, subState, restartCount, observedAt, memoryBytes);
    }

    private static Map<String, String> parseKeyValueLines(String stdout) {
        Map<String, String> properties = new HashMap<>();
        for (String line : stdout.split("\\R")) {
            int eqIndex = line.indexOf('=');
            if (eqIndex <= 0) {
                continue;
            }
            String key = line.substring(0, eqIndex).trim();
            String value = line.substring(eqIndex + 1).trim();
            properties.put(key, value);
        }
        return properties;
    }

    private static ActiveState parseActiveState(String raw) {
        return switch (raw.trim().toUpperCase(Locale.ROOT)) {
            case "ACTIVE" -> ActiveState.ACTIVE;
            case "INACTIVE" -> ActiveState.INACTIVE;
            case "FAILED" -> ActiveState.FAILED;
            case "ACTIVATING" -> ActiveState.ACTIVATING;
            case "DEACTIVATING" -> ActiveState.DEACTIVATING;
            default -> ActiveState.UNKNOWN;
        };
    }

    private static int parseRestartCount(String raw) {
        if (raw == null || raw.isBlank()) {
            return 0;
        }
        try {
            int parsed = Integer.parseInt(raw.trim());
            return Math.max(0, parsed);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static Long parseMemoryBytes(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        if ("[not set]".equalsIgnoreCase(trimmed) || UINT64_MAX.equals(trimmed)) {
            return null;
        }
        try {
            long parsed = Long.parseLong(trimmed);
            return parsed >= 0 ? parsed : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static ServiceStatus unknownStatus(String serviceName, Instant observedAt) {
        return new ServiceStatus(serviceName, ActiveState.UNKNOWN, "unknown", 0, observedAt);
    }
}
