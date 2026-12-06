package com.racpr.controller.policy;

import com.racpr.common.model.ActionType;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thread-safe, bounded in-memory history of approved actions per host and service for rate limiting.
 */
@Component
public class ActionHistory {

    private static final int MAX_ENTRIES_PER_KEY = 256;

    private final ConcurrentHashMap<Key, Deque<Entry>> history = new ConcurrentHashMap<>();

    public void record(String hostId, String targetService, ActionType type, Instant at) {
        if (hostId == null || hostId.isBlank()) {
            throw new IllegalArgumentException("hostId must not be blank");
        }
        Objects.requireNonNull(type, "type must not be null");
        Objects.requireNonNull(at, "at must not be null");
        Key key = new Key(hostId, targetService == null ? "" : targetService);
        Deque<Entry> deque = history.computeIfAbsent(key, ignored -> new ArrayDeque<>());
        synchronized (deque) {
            deque.addLast(new Entry(type, at));
            while (deque.size() > MAX_ENTRIES_PER_KEY) {
                deque.removeFirst();
            }
        }
    }

    public int countRecent(String hostId, String targetService, Instant since) {
        if (hostId == null || hostId.isBlank() || since == null) {
            return 0;
        }
        Key key = new Key(hostId, targetService == null ? "" : targetService);
        Deque<Entry> deque = history.get(key);
        if (deque == null) {
            return 0;
        }
        int count = 0;
        synchronized (deque) {
            for (Entry entry : deque) {
                if (!entry.at().isBefore(since)) {
                    count++;
                }
            }
        }
        return count;
    }

    private record Key(String hostId, String targetService) {}

    private record Entry(ActionType type, Instant at) {}
}
