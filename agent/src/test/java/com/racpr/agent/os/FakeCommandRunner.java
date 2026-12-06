package com.racpr.agent.os;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiFunction;

/**
 * In-memory test double for {@link CommandRunner} that records invocations and returns stubbed outputs.
 */
public class FakeCommandRunner implements CommandRunner {

    public record Invocation(List<String> args, Duration timeout) {
    }

    private final List<Invocation> invocations = new ArrayList<>();
    private BiFunction<List<String>, Duration, CommandOutput> handler =
            (args, timeout) -> new CommandOutput(0, "", "", false);

    public void respondWith(CommandOutput output) {
        this.handler = (args, timeout) -> output;
    }

    public void respondWith(BiFunction<List<String>, Duration, CommandOutput> handler) {
        this.handler = handler;
    }

    @Override
    public CommandOutput run(List<String> args, Duration timeout) {
        List<String> argsCopy = List.copyOf(args);
        invocations.add(new Invocation(argsCopy, timeout));
        return handler.apply(argsCopy, timeout);
    }

    public List<Invocation> invocations() {
        return List.copyOf(invocations);
    }
}
