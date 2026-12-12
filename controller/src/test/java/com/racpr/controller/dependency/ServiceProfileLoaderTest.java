package com.racpr.controller.dependency;

import com.racpr.common.model.ActionType;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ServiceProfileLoaderTest {

    private final DependencyConfigLoader loader = new DependencyConfigLoader();

    @Test
    void loadsAllProfileFieldsAndExposesGraphAccessors() {
        String yaml = """
                services:
                  demo-web:
                    unit: custom-web.service
                    dependsOn: [racpr-mariadb]
                    importance: high
                    healthTarget: website
                    allowedActions: [START_SERVICE, RESTART_SERVICE, CLEAN_PATH]
                    restart: auto
                    diskMount: /var/lib/racpr-demo
                    diskThresholdPercent: 85
                  racpr-mariadb:
                    dependsOn: []
                    importance: critical
                    allowedActions: [START_SERVICE]
                    restart: never
                healthTargets:
                  website:
                    url: http://localhost:8088/
                    timeoutMs: 2000
                """;

        DependencyGraph graph = loader.load(yaml);

        ServiceDefinition web = graph.profileOf("demo-web").orElseThrow();
        assertEquals("custom-web.service", web.unit());
        assertEquals(List.of(ActionType.START_SERVICE, ActionType.RESTART_SERVICE, ActionType.CLEAN_PATH),
                web.allowedActions());
        assertEquals(RestartMode.AUTO, web.restart());
        assertEquals("/var/lib/racpr-demo", web.diskMount());
        assertEquals(85, web.diskThresholdPercent());

        assertEquals(Optional.of(List.of(ActionType.START_SERVICE, ActionType.RESTART_SERVICE, ActionType.CLEAN_PATH)),
                graph.allowedActionsOf("demo-web"));
        assertEquals(Optional.of(RestartMode.AUTO), graph.restartModeOf("demo-web"));

        ServiceDefinition db = graph.profileOf("racpr-mariadb").orElseThrow();
        assertEquals("racpr-mariadb.service", db.unit());
        assertEquals(Optional.of(List.of(ActionType.START_SERVICE)), graph.allowedActionsOf("racpr-mariadb"));
        assertEquals(Optional.of(RestartMode.NEVER), graph.restartModeOf("racpr-mariadb"));
        assertNull(db.diskMount());
        assertNull(db.diskThresholdPercent());
    }

    @Test
    void appliesDefaultsWhenProfileFieldsAreAbsent() {
        String yaml = """
                services:
                  apache2:
                    dependsOn: [mysql]
                    importance: high
                  mysql:
                """;

        DependencyGraph graph = loader.load(yaml);

        ServiceDefinition apache = graph.profileOf("apache2").orElseThrow();
        assertEquals("apache2.service", apache.unit());
        assertEquals(RestartMode.APPROVAL, apache.restart());
        assertNull(apache.allowedActions());
        assertNull(apache.diskMount());
        assertNull(apache.diskThresholdPercent());

        assertEquals(Optional.empty(), graph.allowedActionsOf("apache2"));
        assertEquals(Optional.of(RestartMode.APPROVAL), graph.restartModeOf("apache2"));

        ServiceDefinition mysql = graph.profileOf("mysql").orElseThrow();
        assertEquals("mysql.service", mysql.unit());
        assertEquals(RestartMode.APPROVAL, mysql.restart());
        assertEquals(Optional.empty(), graph.allowedActionsOf("mysql"));
    }

    @Test
    void loadsBothExistingClasspathYamlFiles() {
        DependencyGraph standard = loader.loadFromClasspath("dependencies.yml");
        assertTrue(standard.contains("apache2"));
        assertTrue(standard.contains("mysql"));

        DependencyGraph arch = loader.loadFromClasspath("dependencies-arch.yml");
        assertTrue(arch.contains("demo-web"));
        assertTrue(arch.contains("racpr-mariadb"));
        assertEquals(Optional.of(RestartMode.APPROVAL), arch.restartModeOf("demo-web"));
        assertEquals(Optional.of(RestartMode.NEVER), arch.restartModeOf("racpr-mariadb"));
        assertEquals(Optional.of(List.of(ActionType.START_SERVICE, ActionType.RESTART_SERVICE, ActionType.CLEAN_PATH)),
                arch.allowedActionsOf("demo-web"));
        assertEquals(Optional.of(List.of(ActionType.START_SERVICE)),
                arch.allowedActionsOf("racpr-mariadb"));
        ServiceDefinition web = arch.profileOf("demo-web").orElseThrow();
        assertEquals("/var/lib/racpr-demo", web.diskMount());
        assertEquals(90, web.diskThresholdPercent());
    }

    @Test
    void rejectsUnknownActionInAllowedActions() {
        String yaml = """
                services:
                  demo-web:
                    allowedActions: [START_SERVICE, DROP_DATABASE]
                """;

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> loader.load(yaml));
        assertTrue(ex.getMessage().contains("demo-web"), ex.getMessage());
        assertTrue(ex.getMessage().contains("DROP_DATABASE"), ex.getMessage());
    }

    @Test
    void rejectsUnknownRestartMode() {
        String yaml = """
                services:
                  demo-web:
                    restart: always
                """;

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> loader.load(yaml));
        assertTrue(ex.getMessage().contains("demo-web"), ex.getMessage());
        assertTrue(ex.getMessage().contains("always"), ex.getMessage());
    }

    @Test
    void rejectsDiskMountWithoutThreshold() {
        String yaml = """
                services:
                  demo-web:
                    diskMount: /var/lib/racpr-demo
                """;

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> loader.load(yaml));
        assertTrue(ex.getMessage().contains("demo-web"), ex.getMessage());
        assertTrue(ex.getMessage().contains("diskThresholdPercent"), ex.getMessage());
    }

    @Test
    void rejectsThresholdWithoutDiskMount() {
        String yaml = """
                services:
                  demo-web:
                    diskThresholdPercent: 90
                """;

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> loader.load(yaml));
        assertTrue(ex.getMessage().contains("demo-web"), ex.getMessage());
        assertTrue(ex.getMessage().contains("diskMount"), ex.getMessage());
    }

    @Test
    void rejectsThresholdOutsideOneToHundred() {
        String tooLow = """
                services:
                  demo-web:
                    diskMount: /var/lib/racpr-demo
                    diskThresholdPercent: 0
                """;
        String tooHigh = """
                services:
                  demo-web:
                    diskMount: /var/lib/racpr-demo
                    diskThresholdPercent: 101
                """;

        IllegalArgumentException lowEx = assertThrows(IllegalArgumentException.class, () -> loader.load(tooLow));
        assertTrue(lowEx.getMessage().contains("demo-web"), lowEx.getMessage());
        assertTrue(lowEx.getMessage().contains("100"), lowEx.getMessage());

        IllegalArgumentException highEx = assertThrows(IllegalArgumentException.class, () -> loader.load(tooHigh));
        assertTrue(highEx.getMessage().contains("demo-web"), highEx.getMessage());
        assertTrue(highEx.getMessage().contains("100"), highEx.getMessage());
    }

    @Test
    void rejectsCleanPathWithoutDiskMount() {
        String yaml = """
                services:
                  demo-web:
                    allowedActions: [START_SERVICE, CLEAN_PATH]
                """;

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> loader.load(yaml));
        assertTrue(ex.getMessage().contains("demo-web"), ex.getMessage());
        assertTrue(ex.getMessage().contains("CLEAN_PATH"), ex.getMessage());
        assertTrue(ex.getMessage().contains("diskMount"), ex.getMessage());
    }
}
