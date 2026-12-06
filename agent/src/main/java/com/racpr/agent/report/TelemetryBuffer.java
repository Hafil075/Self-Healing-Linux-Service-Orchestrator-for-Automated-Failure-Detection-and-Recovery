package com.racpr.agent.report;

import com.racpr.common.model.TelemetrySnapshot;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Objects;
import java.util.Optional;

/**
 * Bounded, thread-safe FIFO buffer for telemetry snapshots when the controller is unreachable.
 * Drops the oldest snapshot when full and tracks the drop count.
 */
public class TelemetryBuffer {

    public static final int DEFAULT_CAPACITY = 100;

    private final int capacity;
    private final Deque<TelemetrySnapshot> queue = new ArrayDeque<>();
    private long droppedCount = 0;

    public TelemetryBuffer() {
        this(DEFAULT_CAPACITY);
    }

    public TelemetryBuffer(int capacity) {
        if (capacity <= 0) {
            throw new IllegalArgumentException("capacity must be positive");
        }
        this.capacity = capacity;
    }

    public synchronized void offer(TelemetrySnapshot snapshot) {
        Objects.requireNonNull(snapshot, "snapshot must not be null");
        if (queue.size() == capacity) {
            queue.removeFirst();
            droppedCount++;
        }
        queue.addLast(snapshot);
    }

    public synchronized Optional<TelemetrySnapshot> peek() {
        return Optional.ofNullable(queue.peekFirst());
    }

    public synchronized Optional<TelemetrySnapshot> poll() {
        return Optional.ofNullable(queue.pollFirst());
    }

    public synchronized int size() {
        return queue.size();
    }

    public int capacity() {
        return capacity;
    }

    public synchronized long droppedCount() {
        return droppedCount;
    }
}
