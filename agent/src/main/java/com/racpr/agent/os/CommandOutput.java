package com.racpr.agent.os;

public record CommandOutput(int exitCode, String stdout, String stderr, boolean timedOut) {
}
