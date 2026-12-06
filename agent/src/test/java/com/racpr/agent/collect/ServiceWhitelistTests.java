package com.racpr.agent.collect;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ServiceWhitelistTests {

    @Test
    void allowsConfiguredValidServiceNames() {
        ServiceWhitelist whitelist = new ServiceWhitelist(Set.of("mysql", "apache2", "app@1.service", "db_main-01"));

        assertTrue(whitelist.isAllowed("mysql"));
        assertTrue(whitelist.isAllowed("apache2"));
        assertTrue(whitelist.isAllowed("app@1.service"));
        assertTrue(whitelist.isAllowed("db_main-01"));
        whitelist.requireAllowed("mysql");
    }

    @Test
    void rejectsUnlistedServiceNames() {
        ServiceWhitelist whitelist = new ServiceWhitelist(Set.of("mysql", "apache2"));

        assertFalse(whitelist.isAllowed("nginx"));
        assertThrows(IllegalArgumentException.class, () -> whitelist.requireAllowed("nginx"));
    }

    @Test
    void rejectsCommandInjectionAndMalformedNames() {
        ServiceWhitelist whitelist = new ServiceWhitelist(Set.of("mysql", "apache2"));

        List<String> maliciousInputs = List.of(
                "mysql; rm -rf /",
                "$(id)",
                "a b",
                "mysql\nwhoami",
                "../mysql",
                "");

        for (String input : maliciousInputs) {
            assertFalse(whitelist.isAllowed(input), () -> "Expected rejection for: " + input);
            assertThrows(IllegalArgumentException.class, () -> whitelist.requireAllowed(input));
        }

        assertFalse(whitelist.isAllowed(null));
        assertThrows(IllegalArgumentException.class, () -> whitelist.requireAllowed(null));
    }

    @Test
    void rejectsInvalidServiceNamesWhenConstructingWhitelist() {
        assertThrows(IllegalArgumentException.class, () -> new ServiceWhitelist(List.of("mysql; rm -rf /")));
        assertThrows(IllegalArgumentException.class, () -> new ServiceWhitelist(List.of("$(id)")));
        assertThrows(IllegalArgumentException.class, () -> new ServiceWhitelist(List.of("a b")));
    }
}
