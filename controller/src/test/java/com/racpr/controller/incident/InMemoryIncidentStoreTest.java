package com.racpr.controller.incident;

import com.racpr.controller.diagnosis.Confidence;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InMemoryIncidentStoreTest {

    private static final Instant NOW = Instant.parse("2026-12-07T01:00:00Z");

    @Test
    void enforcesBoundPreferringClosedIncidentsForEviction() {
        InMemoryIncidentStore store = new InMemoryIncidentStore(2);

        Incident open1 = new Incident(
                "inc-1", "vm-1", IncidentStatus.DIAGNOSED, "mysql", Confidence.HIGH, List.of(), NOW, null);
        Incident closed2 = new Incident(
                "inc-2", "vm-2", IncidentStatus.RESOLVED, "mysql", Confidence.HIGH, List.of(), NOW, NOW.plusSeconds(10));
        Incident open3 = new Incident(
                "inc-3", "vm-3", IncidentStatus.DIAGNOSED, "apache2", Confidence.HIGH, List.of(), NOW, null);

        store.save(open1);
        store.save(closed2);
        store.save(open3);

        assertEquals(2, store.findAll().size());
        assertTrue(store.findById("inc-1").isPresent());
        assertTrue(store.findById("inc-2").isEmpty());
        assertTrue(store.findById("inc-3").isPresent());
    }
}
