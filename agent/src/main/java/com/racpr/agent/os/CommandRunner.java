package com.racpr.agent.os;

import java.time.Duration;
import java.util.List;

public interface CommandRunner {
    CommandOutput run(List<String> args, Duration timeout);
}
