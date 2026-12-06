package com.racpr.controller.incident;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Bounded, thread-safe in-memory {@link IncidentStore}.
 */
@Component
public class InMemoryIncidentStore implements IncidentStore {

    public static final int DEFAULT_MAX_INCIDENTS = 500;

    private final int maxIncidents;
    private final Map<String, Incident> incidentsById = new LinkedHashMap<>();

    public InMemoryIncidentStore() {
        this(DEFAULT_MAX_INCIDENTS);
    }

    @Autowired
    public InMemoryIncidentStore(
            @Value("${racpr.incident.max-incidents:500}") int maxIncidents) {
        if (maxIncidents <= 0) {
            throw new IllegalArgumentException("maxIncidents must be positive");
        }
        this.maxIncidents = maxIncidents;
    }

    @Override
    public synchronized Incident save(Incident incident) {
        Objects.requireNonNull(incident, "incident must not be null");
        if (!incidentsById.containsKey(incident.id()) && incidentsById.size() >= maxIncidents) {
            evictOldest();
        }
        incidentsById.put(incident.id(), incident);
        return incident;
    }

    @Override
    public synchronized Optional<Incident> findById(String id) {
        if (id == null || id.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(incidentsById.get(id));
    }

    @Override
    public synchronized Optional<Incident> findOpenByHost(String hostId) {
        if (hostId == null || hostId.isBlank()) {
            return Optional.empty();
        }
        List<Incident> all = new ArrayList<>(incidentsById.values());
        for (int i = all.size() - 1; i >= 0; i--) {
            Incident incident = all.get(i);
            if (hostId.equals(incident.hostId()) && incident.isOpen()) {
                return Optional.of(incident);
            }
        }
        return Optional.empty();
    }

    @Override
    public synchronized List<Incident> findAll() {
        List<Incident> list = new ArrayList<>(incidentsById.values());
        Collections.reverse(list);
        return List.copyOf(list);
    }

    @Override
    public synchronized List<Incident> findByHost(String hostId) {
        if (hostId == null || hostId.isBlank()) {
            return List.of();
        }
        List<Incident> result = new ArrayList<>();
        List<Incident> all = new ArrayList<>(incidentsById.values());
        for (int i = all.size() - 1; i >= 0; i--) {
            Incident incident = all.get(i);
            if (hostId.equals(incident.hostId())) {
                result.add(incident);
            }
        }
        return List.copyOf(result);
    }

    private void evictOldest() {
        Iterator<Map.Entry<String, Incident>> it = incidentsById.entrySet().iterator();
        while (it.hasNext()) {
            if (!it.next().getValue().isOpen()) {
                it.remove();
                return;
            }
        }
        // Fallback: if all stored incidents are open, evict the oldest entry.
        Iterator<Map.Entry<String, Incident>> fallback = incidentsById.entrySet().iterator();
        if (fallback.hasNext()) {
            fallback.next();
            fallback.remove();
        }
    }
}
