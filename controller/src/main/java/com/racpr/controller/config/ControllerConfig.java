package com.racpr.controller.config;

import com.racpr.controller.dependency.DependencyConfigLoader;
import com.racpr.controller.dependency.DependencyGraph;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Core Spring beans for the RACPR controller.
 */
@Configuration
@EnableConfigurationProperties(PolicyProperties.class)
public class ControllerConfig {

    @Bean
    public Clock systemClock() {
        return Clock.systemUTC();
    }

    @Bean
    public DependencyGraph dependencyGraph(
            DependencyConfigLoader loader,
            @Value("${racpr.dependencies.path:dependencies.yml}") String resourcePath) {
        return loader.loadFromClasspath(resourcePath);
    }

    @Bean(name = "incidentExecutor", destroyMethod = "shutdown")
    public ExecutorService incidentExecutor() {
        return Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "racpr-incident-worker");
            thread.setDaemon(true);
            return thread;
        });
    }
}
