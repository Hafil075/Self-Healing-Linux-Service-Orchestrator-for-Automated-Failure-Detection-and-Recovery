package com.racpr.agent.collect;

public record HealthTarget(String name, String url, long timeoutMs) {
}
