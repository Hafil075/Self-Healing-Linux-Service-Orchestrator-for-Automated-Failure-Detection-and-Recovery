package com.racpr.controller.incident;

import java.util.List;
import java.util.Optional;

/**
 * Storage contract for controller incident records.
 */
public interface IncidentStore {

    Incident save(Incident incident);

    Optional<Incident> findById(String id);

    Optional<Incident> findOpenByHost(String hostId);

    List<Incident> findAll();

    List<Incident> findByHost(String hostId);
}
