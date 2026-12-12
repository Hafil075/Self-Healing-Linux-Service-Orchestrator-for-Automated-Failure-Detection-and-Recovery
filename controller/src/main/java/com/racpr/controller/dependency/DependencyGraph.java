package com.racpr.controller.dependency;

import com.racpr.common.model.ActionType;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Immutable directed acyclic graph (DAG) of service dependencies.
 *
 * <p>Edge semantics: if service A {@code dependsOn} service B, then B is upstream of A
 * and A is downstream of B.
 */
public final class DependencyGraph {

    private static final DependencyGraph EMPTY =
            new DependencyGraph(Map.of(), Map.of());

    private final Map<String, ServiceDefinition> services;
    private final Map<String, Set<String>> directUpstream;
    private final Map<String, Set<String>> directDownstream;
    private final Map<String, HealthTargetDefinition> healthTargets;

    private DependencyGraph(
            Map<String, ServiceDefinition> services,
            Map<String, HealthTargetDefinition> healthTargets) {
        Map<String, ServiceDefinition> serviceCopy = new LinkedHashMap<>();
        Map<String, Set<String>> upstreamCopy = new LinkedHashMap<>();
        Map<String, Set<String>> downstreamBuilders = new LinkedHashMap<>();

        for (String name : services.keySet()) {
            downstreamBuilders.put(name, new LinkedHashSet<>());
        }

        for (Map.Entry<String, ServiceDefinition> entry : services.entrySet()) {
            String serviceName = entry.getKey();
            ServiceDefinition def = entry.getValue();
            serviceCopy.put(serviceName, def);

            Set<String> deps = new LinkedHashSet<>(def.dependsOn());
            upstreamCopy.put(serviceName, Collections.unmodifiableSet(deps));
            for (String dep : deps) {
                downstreamBuilders.get(dep).add(serviceName);
            }
        }

        Map<String, Set<String>> downstreamCopy = new LinkedHashMap<>();
        for (Map.Entry<String, Set<String>> entry : downstreamBuilders.entrySet()) {
            downstreamCopy.put(entry.getKey(), Collections.unmodifiableSet(entry.getValue()));
        }

        this.services = Collections.unmodifiableMap(serviceCopy);
        this.directUpstream = Collections.unmodifiableMap(upstreamCopy);
        this.directDownstream = Collections.unmodifiableMap(downstreamCopy);
        this.healthTargets = Collections.unmodifiableMap(new LinkedHashMap<>(healthTargets));
    }

    public static DependencyGraph empty() {
        return EMPTY;
    }

    public static DependencyGraph of(Map<String, ServiceDefinition> services) {
        return of(services, Map.of());
    }

    public static DependencyGraph of(
            Map<String, ServiceDefinition> services,
            Map<String, HealthTargetDefinition> healthTargets) {
        Objects.requireNonNull(services, "services must not be null");
        Objects.requireNonNull(healthTargets, "healthTargets must not be null");
        if (services.isEmpty() && healthTargets.isEmpty()) {
            return EMPTY;
        }
        validate(services);
        return new DependencyGraph(services, healthTargets);
    }

    private static void validate(Map<String, ServiceDefinition> services) {
        for (Map.Entry<String, ServiceDefinition> entry : services.entrySet()) {
            String name = entry.getKey();
            ServiceDefinition def = entry.getValue();
            if (name == null || name.isBlank()) {
                throw new IllegalArgumentException("Service name must not be blank");
            }
            if (def == null || !name.equals(def.name())) {
                throw new IllegalArgumentException("Service key and definition name mismatch for '" + name + "'");
            }
            for (String dep : def.dependsOn()) {
                if (name.equals(dep)) {
                    throw new IllegalArgumentException("Service '" + name + "' cannot depend on itself");
                }
                if (!services.containsKey(dep)) {
                    throw new IllegalArgumentException(
                            "Service '" + name + "' depends on undefined service '" + dep + "'");
                }
            }
        }
        detectCycles(services);
    }

    private static void detectCycles(Map<String, ServiceDefinition> services) {
        // 0 = unvisited, 1 = visiting (on active DFS stack), 2 = visited
        Map<String, Integer> state = new HashMap<>();
        List<String> path = new ArrayList<>();
        for (String service : services.keySet()) {
            if (state.getOrDefault(service, 0) == 0) {
                dfsCheckCycle(service, services, state, path);
            }
        }
    }

    private static void dfsCheckCycle(
            String current,
            Map<String, ServiceDefinition> services,
            Map<String, Integer> state,
            List<String> path) {
        state.put(current, 1);
        path.add(current);

        for (String dep : services.get(current).dependsOn()) {
            int depState = state.getOrDefault(dep, 0);
            if (depState == 1) {
                int cycleStart = path.indexOf(dep);
                List<String> cycle = new ArrayList<>(path.subList(cycleStart, path.size()));
                cycle.add(dep);
                throw new IllegalArgumentException(
                        "Dependency cycle detected: " + String.join(" -> ", cycle));
            }
            if (depState == 0) {
                dfsCheckCycle(dep, services, state, path);
            }
        }

        path.remove(path.size() - 1);
        state.put(current, 2);
    }

    public boolean contains(String service) {
        return service != null && services.containsKey(service);
    }

    public Optional<ServiceImportance> importanceOf(String service) {
        if (service == null) {
            return Optional.empty();
        }
        ServiceDefinition def = services.get(service);
        return def == null ? Optional.empty() : Optional.of(def.importance());
    }

    public Optional<String> healthTargetOf(String service) {
        if (service == null) {
            return Optional.empty();
        }
        ServiceDefinition def = services.get(service);
        return def == null ? Optional.empty() : def.optionalHealthTarget();
    }

    public Optional<HealthTargetDefinition> healthTargetDefinition(String targetName) {
        if (targetName == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(healthTargets.get(targetName));
    }

    public Optional<ServiceDefinition> definitionOf(String service) {
        if (service == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(services.get(service));
    }

    public Optional<ServiceDefinition> profileOf(String service) {
        return definitionOf(service);
    }

    public Optional<List<ActionType>> allowedActionsOf(String service) {
        return definitionOf(service).map(ServiceDefinition::allowedActions);
    }

    public Optional<RestartMode> restartModeOf(String service) {
        return definitionOf(service).map(ServiceDefinition::restart);
    }

    public Set<String> servicesForHealthTarget(String targetName) {
        if (targetName == null || targetName.isBlank()) {
            return Set.of();
        }
        Set<String> matching = new LinkedHashSet<>();
        for (ServiceDefinition def : services.values()) {
            if (targetName.equals(def.healthTarget())) {
                matching.add(def.name());
            }
        }
        return Collections.unmodifiableSet(matching);
    }

    public Set<String> services() {
        return services.keySet();
    }

    /**
     * Services that {@code service} directly depends on.
     */
    public Set<String> directUpstream(String service) {
        if (service == null) {
            return Set.of();
        }
        return directUpstream.getOrDefault(service, Set.of());
    }

    /**
     * All services that {@code service} directly or transitively depends on.
     */
    public Set<String> transitiveUpstream(String service) {
        return traverseFrom(service, directUpstream);
    }

    /**
     * Services that directly depend on {@code service}.
     */
    public Set<String> directDownstream(String service) {
        if (service == null) {
            return Set.of();
        }
        return directDownstream.getOrDefault(service, Set.of());
    }

    /**
     * All services that directly or transitively depend on {@code service}.
     */
    public Set<String> transitiveDownstream(String service) {
        return traverseFrom(service, directDownstream);
    }

    private Set<String> traverseFrom(String start, Map<String, Set<String>> adjacency) {
        if (start == null || !services.containsKey(start)) {
            return Set.of();
        }
        Set<String> visited = new LinkedHashSet<>();
        Deque<String> queue = new ArrayDeque<>(adjacency.getOrDefault(start, Set.of()));
        while (!queue.isEmpty()) {
            String next = queue.poll();
            if (visited.add(next)) {
                for (String neighbor : adjacency.getOrDefault(next, Set.of())) {
                    if (!visited.contains(neighbor)) {
                        queue.add(neighbor);
                    }
                }
            }
        }
        return Collections.unmodifiableSet(visited);
    }
}
