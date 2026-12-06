package com.racpr.agent.report;

import com.racpr.common.model.TelemetrySnapshot;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TelemetryBufferTests {

    @Test
    void enforcesBoundsAndDropsOldestInFifoOrder() {
        TelemetryBuffer buffer = new TelemetryBuffer(3);
        TelemetrySnapshot s1 = snapshot("h1", 1);
        TelemetrySnapshot s2 = snapshot("h1", 2);
        TelemetrySnapshot s3 = snapshot("h1", 3);
        TelemetrySnapshot s4 = snapshot("h1", 4);
        TelemetrySnapshot s5 = snapshot("h1", 5);

        buffer.offer(s1);
        buffer.offer(s2);
        buffer.offer(s3);
        assertEquals(3, buffer.size());
        assertEquals(0, buffer.droppedCount());

        buffer.offer(s4);
        buffer.offer(s5);
        assertEquals(3, buffer.size());
        assertEquals(2, buffer.droppedCount());

        assertEquals(s3, buffer.peek().orElseThrow());
        assertEquals(s3, buffer.poll().orElseThrow());
        assertEquals(s4, buffer.poll().orElseThrow());
        assertEquals(s5, buffer.poll().orElseThrow());
        assertTrue(buffer.poll().isEmpty());
        assertEquals(0, buffer.size());
    }

    @Test
    void rejectsNonPositiveCapacity() {
        assertThrows(IllegalArgumentException.class, () -> new TelemetryBuffer(0));
        assertThrows(IllegalArgumentException.class, () -> new TelemetryBuffer(-5));
    }

    @Test
    void supportsConcurrentOffersAndPollsWithoutExceedingCapacity() throws Exception {
        int capacity = 25;
        int producers = 4;
        int perProducer = 200;
        TelemetryBuffer buffer = new TelemetryBuffer(capacity);

        ExecutorService pool = Executors.newFixedThreadPool(producers + 1);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();

        for (int p = 0; p < producers; p++) {
            final int producerId = p;
            futures.add(pool.submit(() -> {
                start.await();
                for (int i = 0; i < perProducer; i++) {
                    buffer.offer(snapshot("p-" + producerId, i));
                    assertTrue(buffer.size() <= capacity);
                }
                return null;
            }));
        }

        Future<Integer> consumer = pool.submit(() -> {
            start.await();
            int consumed = 0;
            for (int i = 0; i < producers * perProducer; i++) {
                if (buffer.poll().isPresent()) {
                    consumed++;
                }
            }
            return consumed;
        });

        start.countDown();
        for (Future<?> f : futures) {
            f.get();
        }
        int consumed = consumer.get();
        pool.shutdownNow();

        int remaining = 0;
        while (buffer.poll().isPresent()) {
            remaining++;
        }

        assertEquals(producers * perProducer, consumed + remaining + buffer.droppedCount());
    }

    private static TelemetrySnapshot snapshot(String hostId, long secondsOffset) {
        return new TelemetrySnapshot(
                hostId,
                Instant.EPOCH.plusSeconds(secondsOffset),
                List.of(),
                List.of());
    }
}
