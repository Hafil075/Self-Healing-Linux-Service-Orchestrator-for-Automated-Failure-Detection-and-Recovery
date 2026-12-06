package com.racpr.controller.telemetry;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.racpr.common.model.ActiveState;
import com.racpr.common.model.HealthCheckResult;
import com.racpr.common.model.ServiceStatus;
import com.racpr.common.model.TelemetrySnapshot;
import com.racpr.controller.incident.IncidentService;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class TelemetryServiceTest {

    private final TelemetryStore store = new InMemoryTelemetryStore(10);
    private final TelemetryService service = new TelemetryService(store);

    @Test
    void recordsAndQueriesSnapshots() {
        Instant now = Instant.parse("2026-12-06T12:00:00Z");
        TelemetrySnapshot snapshot = new TelemetrySnapshot(
                "vm-1",
                now,
                List.of(new ServiceStatus("apache2", ActiveState.ACTIVE, "running", 0, now)),
                List.of(new HealthCheckResult("website", "http://localhost/health", 200, 10L, true, null, now)));

        service.recordSnapshot(snapshot);

        assertEquals(Optional.of(snapshot), service.latestForHost("vm-1"));
        assertEquals(List.of(snapshot), service.recentForHost("vm-1", 5));
    }

    @Test
    void rejectsNullSnapshotOrBlankHostId() {
        Instant now = Instant.parse("2026-12-06T12:00:00Z");
        assertThrows(IllegalArgumentException.class, () -> service.recordSnapshot(null));
        assertThrows(IllegalArgumentException.class,
                () -> service.recordSnapshot(new TelemetrySnapshot("  ", now, List.of(), List.of())));
    }

    @Test
    void swallowsAndLogsExceptionFromAsyncIncidentProcessing() throws Exception {
        IncidentService failingIncidentService = mock(IncidentService.class);
        Instant now = Instant.parse("2026-12-07T01:00:00Z");
        TelemetrySnapshot snapshot = new TelemetrySnapshot(
                "vm-1", now, List.of(), List.of());
        doThrow(new IllegalStateException("simulated failure")).when(failingIncidentService).process(snapshot);

        Logger logger = (Logger) LoggerFactory.getLogger(TelemetryService.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);

        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            TelemetryService asyncService = new TelemetryService(store, failingIncidentService, executor);
            asyncService.recordSnapshot(snapshot);
            executor.submit(() -> {}).get(5, TimeUnit.SECONDS);

            verify(failingIncidentService).process(snapshot);
            assertEquals(Optional.of(snapshot), store.latestForHost("vm-1"));
            assertTrue(appender.list.stream().anyMatch(event ->
                    event.getLevel() == Level.ERROR
                            && event.getFormattedMessage().contains("vm-1")));
        } finally {
            logger.detachAppender(appender);
            executor.shutdownNow();
        }
    }
}
