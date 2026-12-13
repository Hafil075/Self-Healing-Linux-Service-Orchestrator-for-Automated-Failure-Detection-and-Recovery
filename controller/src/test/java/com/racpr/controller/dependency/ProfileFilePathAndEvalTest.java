package com.racpr.controller.dependency;

import com.racpr.common.model.ActionType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProfileFilePathAndEvalTest {

    private final DependencyConfigLoader loader = new DependencyConfigLoader();

    @Test
    void loadsFileLocationAndFailsWithMissingPathInMessage(@TempDir Path tempDir) throws Exception {
        Path profileFile = tempDir.resolve("custom-deps.yml");
        Files.writeString(profileFile, """
                services:
                  demo-web:
                    unit: demo-web.service
                    dependsOn: [racpr-mariadb]
                    healthTarget: website
                    allowedActions: [START_SERVICE, RESTART_SERVICE, CLEAN_PATH]
                    restart: auto
                    diskMount: /var/lib/racpr-demo
                    diskThresholdPercent: 90
                  racpr-mariadb:
                    allowedActions: [START_SERVICE]
                    restart: never
                healthTargets:
                  website:
                    url: http://localhost:8088/
                    timeoutMs: 2000
                """);

        DependencyGraph fromFile = loader.loadLocation("file:" + profileFile.toAbsolutePath());
        assertTrue(fromFile.contains("demo-web"));
        assertTrue(fromFile.contains("racpr-mariadb"));
        assertEquals(RestartMode.AUTO, fromFile.restartModeOf("demo-web").orElseThrow());

        Path missing = tempDir.resolve("does-not-exist.yml");
        IllegalArgumentException ex = assertThrows(
                IllegalArgumentException.class,
                () -> loader.loadLocation("file:" + missing.toAbsolutePath()));
        assertTrue(ex.getMessage().contains("does-not-exist.yml"), ex.getMessage());
    }

    @Test
    void loadsDependenciesArchEvalFromClasspathWithAutoRestartAndCleanPath() {
        DependencyGraph evalGraph = loader.loadLocation("dependencies-arch-eval.yml");
        ServiceDefinition web = evalGraph.profileOf("demo-web").orElseThrow();
        assertEquals(RestartMode.AUTO, web.restart());
        assertEquals("/var/lib/racpr-demo", web.diskMount());
        assertEquals(90, web.diskThresholdPercent());
        assertEquals(List.of(ActionType.START_SERVICE, ActionType.RESTART_SERVICE, ActionType.CLEAN_PATH),
                web.allowedActions());

        ServiceDefinition db = evalGraph.profileOf("racpr-mariadb").orElseThrow();
        assertEquals(RestartMode.NEVER, db.restart());
        assertEquals(List.of(ActionType.START_SERVICE), db.allowedActions());
    }
}
