package com.racpr.controller.dependency;

import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DependencyGraphTest {

    private final DependencyConfigLoader loader = new DependencyConfigLoader();

    @Test
    void loadsApacheToMysqlConfigFromClasspathResource() {
        DependencyGraph graph = loader.loadFromClasspath("dependencies.yml");

        assertTrue(graph.contains("apache2"));
        assertTrue(graph.contains("mysql"));
        assertEquals(Optional.of(ServiceImportance.HIGH), graph.importanceOf("apache2"));
        assertEquals(Optional.of(ServiceImportance.CRITICAL), graph.importanceOf("mysql"));
        assertEquals(Optional.of("website"), graph.healthTargetOf("apache2"));
        assertEquals(Optional.empty(), graph.healthTargetOf("mysql"));

        HealthTargetDefinition website = graph.healthTargetDefinition("website").orElseThrow();
        assertEquals("http://localhost/health", website.url());
        assertEquals(2000L, website.timeoutMs());

        assertEquals(Set.of("mysql"), graph.directUpstream("apache2"));
        assertEquals(Set.of("mysql"), graph.transitiveUpstream("apache2"));
        assertEquals(Set.of(), graph.directDownstream("apache2"));
        assertEquals(Set.of(), graph.transitiveDownstream("apache2"));

        assertEquals(Set.of(), graph.directUpstream("mysql"));
        assertEquals(Set.of("apache2"), graph.directDownstream("mysql"));
        assertEquals(Set.of("apache2"), graph.transitiveDownstream("mysql"));
    }

    @Test
    void resolvesTransitiveChainUpstreamAndDownstream() {
        String yaml = """
                services:
                  a:
                    dependsOn: [b]
                    importance: low
                  b:
                    dependsOn: [c]
                    importance: medium
                  c:
                    dependsOn: []
                    importance: critical
                """;

        DependencyGraph graph = loader.load(yaml);

        assertEquals(Set.of("b"), graph.directUpstream("a"));
        assertEquals(Set.of("b", "c"), graph.transitiveUpstream("a"));
        assertEquals(Set.of("c"), graph.directUpstream("b"));
        assertEquals(Set.of("c"), graph.transitiveUpstream("b"));
        assertEquals(Set.of(), graph.directUpstream("c"));
        assertEquals(Set.of(), graph.transitiveUpstream("c"));

        assertEquals(Set.of("b"), graph.directDownstream("c"));
        assertEquals(Set.of("b", "a"), graph.transitiveDownstream("c"));
        assertEquals(Set.of("a"), graph.directDownstream("b"));
        assertEquals(Set.of("a"), graph.transitiveDownstream("b"));
        assertEquals(Set.of(), graph.directDownstream("a"));
        assertEquals(Set.of(), graph.transitiveDownstream("a"));
    }

    @Test
    void resolvesDiamondDependenciesWithoutDuplicates() {
        String yaml = """
                services:
                  api:
                    dependsOn: [auth, catalog]
                    importance: high
                  auth:
                    dependsOn: [postgres]
                    importance: high
                  catalog:
                    dependsOn: [postgres]
                    importance: medium
                  postgres:
                    dependsOn: []
                    importance: critical
                """;

        DependencyGraph graph = loader.load(yaml);

        assertEquals(Set.of("auth", "catalog"), graph.directUpstream("api"));
        assertEquals(Set.of("auth", "catalog", "postgres"), graph.transitiveUpstream("api"));

        assertEquals(Set.of("auth", "catalog"), graph.directDownstream("postgres"));
        assertEquals(Set.of("auth", "catalog", "api"), graph.transitiveDownstream("postgres"));
    }

    @Test
    void rejectsDirectCycleWithClearMessage() {
        String yaml = """
                services:
                  a:
                    dependsOn: [b]
                    importance: high
                  b:
                    dependsOn: [a]
                    importance: high
                """;

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> loader.load(yaml));
        assertTrue(ex.getMessage().toLowerCase().contains("cycle"), ex.getMessage());
        assertTrue(ex.getMessage().contains("a -> b -> a"), ex.getMessage());
    }

    @Test
    void rejectsIndirectCycleWithClearMessage() {
        String yaml = """
                services:
                  web:
                    dependsOn: [app]
                  app:
                    dependsOn: [cache]
                  cache:
                    dependsOn: [db]
                  db:
                    dependsOn: [app]
                """;

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> loader.load(yaml));
        assertTrue(ex.getMessage().toLowerCase().contains("cycle"), ex.getMessage());
        assertTrue(ex.getMessage().contains("app -> cache -> db -> app"), ex.getMessage());
    }

    @Test
    void rejectsSelfDependencyWithClearMessage() {
        String yaml = """
                services:
                  apache2:
                    dependsOn: [apache2]
                    importance: high
                """;

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> loader.load(yaml));
        assertTrue(ex.getMessage().contains("apache2"), ex.getMessage());
        assertTrue(ex.getMessage().toLowerCase().contains("itself"), ex.getMessage());
    }

    @Test
    void rejectsUndefinedDependencyWithClearMessage() {
        String yaml = """
                services:
                  apache2:
                    dependsOn: [redis]
                    importance: high
                """;

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> loader.load(yaml));
        assertTrue(ex.getMessage().contains("apache2"), ex.getMessage());
        assertTrue(ex.getMessage().contains("redis"), ex.getMessage());
        assertTrue(ex.getMessage().toLowerCase().contains("undefined"), ex.getMessage());
    }

    @Test
    void handlesEmptyConfigsSafely() {
        for (String emptyYaml : new String[]{"", "   \n# comment only\n", "{}", "services: {}"}) {
            DependencyGraph graph = loader.load(emptyYaml);
            assertNotNull(graph);
            assertTrue(graph.services().isEmpty());
            assertFalse(graph.contains("apache2"));
            assertEquals(Optional.empty(), graph.importanceOf("apache2"));
            assertEquals(Set.of(), graph.directUpstream("apache2"));
            assertEquals(Set.of(), graph.transitiveUpstream("apache2"));
            assertEquals(Set.of(), graph.directDownstream("apache2"));
            assertEquals(Set.of(), graph.transitiveDownstream("apache2"));
        }
    }

    @Test
    void unknownAndNullLookupsReturnEmptyNeverNull() {
        DependencyGraph graph = loader.loadFromClasspath("dependencies.yml");

        assertFalse(graph.contains("nonexistent"));
        assertFalse(graph.contains(null));

        assertEquals(Optional.empty(), graph.importanceOf("nonexistent"));
        assertEquals(Optional.empty(), graph.importanceOf(null));

        assertEquals(Set.of(), graph.directUpstream("nonexistent"));
        assertEquals(Set.of(), graph.transitiveUpstream("nonexistent"));
        assertEquals(Set.of(), graph.directDownstream("nonexistent"));
        assertEquals(Set.of(), graph.transitiveDownstream("nonexistent"));

        assertEquals(Set.of(), graph.directUpstream(null));
        assertEquals(Set.of(), graph.transitiveUpstream(null));
        assertEquals(Set.of(), graph.directDownstream(null));
        assertEquals(Set.of(), graph.transitiveDownstream(null));
    }

    @Test
    void graphCollectionsAreImmutable() {
        DependencyGraph graph = loader.loadFromClasspath("dependencies.yml");

        assertThrows(UnsupportedOperationException.class, () -> graph.services().add("redis"));
        assertThrows(UnsupportedOperationException.class, () -> graph.directUpstream("apache2").add("redis"));
        assertThrows(UnsupportedOperationException.class, () -> graph.transitiveUpstream("apache2").add("redis"));
        assertThrows(UnsupportedOperationException.class, () -> graph.directDownstream("mysql").add("redis"));
        assertThrows(UnsupportedOperationException.class, () -> graph.transitiveDownstream("mysql").add("redis"));
    }

    @Test
    void rejectsInvalidImportanceValue() {
        String yaml = """
                services:
                  mysql:
                    dependsOn: []
                    importance: extreme
                """;

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> loader.load(yaml));
        assertTrue(ex.getMessage().contains("extreme"), ex.getMessage());
        assertTrue(ex.getMessage().contains("mysql"), ex.getMessage());
    }
}
