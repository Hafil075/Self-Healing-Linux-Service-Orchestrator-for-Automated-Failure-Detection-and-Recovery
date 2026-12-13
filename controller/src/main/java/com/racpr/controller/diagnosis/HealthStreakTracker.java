package com.racpr.controller.diagnosis;

import com.racpr.common.model.HealthCheckResult;
import com.racpr.common.model.TelemetrySnapshot;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Tracks consecutive unhealthy health-check streaks per {@code hostId + healthTarget}.
 * Any healthy observation resets the streak to zero.
 */
@Component
public class HealthStreakTracker {

    private final ConcurrentHashMap<StreakKey, Integer> streaks = new ConcurrentHashMap<>();

    public void recordSnapshot(TelemetrySnapshot snapshot) {
        Objects.requireNonNull(snapshot, "snapshot must not be null");
        String hostId = snapshot.hostId();
        if (hostId == null || hostId.isBlank() || snapshot.healthChecks() == null) {
            return;
        }
        for (HealthCheckResult check : snapshot.healthChecks()) {
            if (check == null || check.targetName() == null || check.targetName().isBlank()) {
                continue;
            }
            StreakKey key = new StreakKey(hostId, check.targetName());
            if (check.healthy()) {
                streaks.remove(key);
            } else {
                streaks.merge(key, 1, Integer::sum);
            }
        }
    }

    public int streak(String hostId, String healthTarget) {
        if (hostId == null || healthTarget == null) {
            return 0;
        }
        return streaks.getOrDefault(new StreakKey(hostId, healthTarget), 0);
    }

    public Map<String, Integer> streaksForHost(String hostId) {
        if (hostId == null || hostId.isBlank()) {
            return Map.of();
        }
        Map<String, Integer> result = new LinkedHashMap<>();
        streaks.forEach((key, count) -> {
            if (hostId.equals(key.hostId()) && count != null && count > 0) {
                result.put(key.healthTarget(), count);
            }
        });
        return Map.copyOf(result);
    }

    public void reset(String hostId, String healthTarget) {
        if (hostId != null && healthTarget != null) {
            streaks.remove(new StreakKey(hostId, healthTarget));
        }
    }

    public void clearHost(String hostId) {
        if (hostId == null) {
            return;
        }
        streaks.keySet().removeIf(k -> hostId.equals(k.hostId()));
    }

    private record StreakKey(String hostId, String healthTarget) {}
}
