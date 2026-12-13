package com.racpr.agent.report;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.racpr.common.model.ActiveState;
import com.racpr.common.model.HealthCheckResult;
import com.racpr.common.model.ServiceStatus;
import com.racpr.common.model.TelemetrySnapshot;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RestTelemetrySenderTests {

    private static final Instant FIXED_TIME = Instant.parse("2026-12-06T12:00:00Z");

    private final ObjectMapper objectMapper = Jackson2ObjectMapperBuilder.json()
            .featuresToDisable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .build();
    private HttpServer server;
    private ExecutorService serverExecutor;

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
        if (serverExecutor != null) {
            serverExecutor.shutdownNow();
        }
    }

    @Test
    void returnsSentOn202AndPostsIso8601JsonToExpectedPath() throws IOException {
        AtomicReference<String> receivedMethod = new AtomicReference<>();
        AtomicReference<String> receivedPath = new AtomicReference<>();
        AtomicReference<String> receivedBody = new AtomicReference<>();

        startServer(202, 0, receivedMethod, receivedPath, receivedBody);

        RestTelemetrySender sender = new RestTelemetrySender(
                org.springframework.web.client.RestClient.builder(),
                baseUrl(),
                objectMapper,
                Duration.ofSeconds(1),
                Duration.ofSeconds(1));

        SendOutcome outcome = sender.send(sampleSnapshot());

        assertEquals(SendOutcome.SENT, outcome);
        assertEquals("POST", receivedMethod.get());
        assertEquals("/api/v1/telemetry", receivedPath.get());

        String json = receivedBody.get();
        assertNotNull(json);
        assertTrue(json.contains("\"hostId\":\"vm-1\""), () -> "Unexpected JSON: " + json);
        assertTrue(json.contains("\"collectedAt\":\"2026-12-06T12:00:00Z\""), () -> "Unexpected JSON: " + json);
        assertTrue(json.contains("\"observedAt\":\"2026-12-06T12:00:00Z\""), () -> "Unexpected JSON: " + json);
        assertTrue(json.contains("\"checkedAt\":\"2026-12-06T12:00:00Z\""), () -> "Unexpected JSON: " + json);
    }

    @Test
    void returnsRejectedOnHttp400() throws IOException {
        startServer(400, 0, new AtomicReference<>(), new AtomicReference<>(), new AtomicReference<>());

        RestTelemetrySender sender = new RestTelemetrySender(
                org.springframework.web.client.RestClient.builder(),
                baseUrl(),
                objectMapper,
                Duration.ofSeconds(1),
                Duration.ofSeconds(1));

        assertEquals(SendOutcome.REJECTED, sender.send(sampleSnapshot()));
    }

    @Test
    void returnsUnreachableOnClosedPort() throws IOException {
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            closedPort = socket.getLocalPort();
        }

        RestTelemetrySender sender = new RestTelemetrySender(
                org.springframework.web.client.RestClient.builder(),
                "http://127.0.0.1:" + closedPort,
                objectMapper,
                Duration.ofMillis(500),
                Duration.ofMillis(500));

        assertEquals(SendOutcome.UNREACHABLE, sender.send(sampleSnapshot()));
    }

    @Test
    void returnsUnreachableOnSlowServerTimeout() throws IOException {
        startServer(202, 500, new AtomicReference<>(), new AtomicReference<>(), new AtomicReference<>());

        RestTelemetrySender sender = new RestTelemetrySender(
                org.springframework.web.client.RestClient.builder(),
                baseUrl(),
                objectMapper,
                Duration.ofMillis(500),
                Duration.ofMillis(100));

        assertEquals(SendOutcome.UNREACHABLE, sender.send(sampleSnapshot()));
    }

    @Test
    void sendsAgentTokenHeaderWhenConfiguredAndOmitsWhenBlank() throws IOException {
        AtomicReference<List<String>> receivedTokenHeader = new AtomicReference<>();
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        serverExecutor = Executors.newCachedThreadPool();
        server.setExecutor(serverExecutor);
        server.createContext("/", exchange -> {
            List<String> values = exchange.getRequestHeaders().get("X-Agent-Token");
            receivedTokenHeader.set(values);
            try (InputStream in = exchange.getRequestBody()) {
                in.readAllBytes();
            }
            try (exchange) {
                exchange.sendResponseHeaders(202, -1);
            }
        });
        server.start();

        RestTelemetrySender withToken = new RestTelemetrySender(
                org.springframework.web.client.RestClient.builder(),
                baseUrl(),
                objectMapper,
                Duration.ofSeconds(1),
                Duration.ofSeconds(1),
                "agent-secret-42");
        assertEquals(SendOutcome.SENT, withToken.send(sampleSnapshot()));
        assertEquals(List.of("agent-secret-42"), receivedTokenHeader.get());

        receivedTokenHeader.set(List.of("sentinel"));
        RestTelemetrySender blankToken = new RestTelemetrySender(
                org.springframework.web.client.RestClient.builder(),
                baseUrl(),
                objectMapper,
                Duration.ofSeconds(1),
                Duration.ofSeconds(1),
                "   ");
        assertEquals(SendOutcome.SENT, blankToken.send(sampleSnapshot()));
        assertFalse(receivedTokenHeader.get() != null && !receivedTokenHeader.get().isEmpty());
    }

    private void startServer(
            int statusCode,
            long delayMs,
            AtomicReference<String> methodRef,
            AtomicReference<String> pathRef,
            AtomicReference<String> bodyRef) throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        serverExecutor = Executors.newCachedThreadPool();
        server.setExecutor(serverExecutor);
        server.createContext("/", exchange -> {
            methodRef.set(exchange.getRequestMethod());
            pathRef.set(exchange.getRequestURI().getPath());
            try (InputStream in = exchange.getRequestBody()) {
                bodyRef.set(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            }
            if (delayMs > 0) {
                try {
                    Thread.sleep(delayMs);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            try (exchange) {
                exchange.sendResponseHeaders(statusCode, -1);
            } catch (IOException ignored) {
                // Client may have closed connection on read timeout.
            }
        });
        server.start();
    }

    private String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private static TelemetrySnapshot sampleSnapshot() {
        return new TelemetrySnapshot(
                "vm-1",
                FIXED_TIME,
                List.of(new ServiceStatus("mysql", ActiveState.ACTIVE, "running", 0, FIXED_TIME)),
                List.of(new HealthCheckResult("website", "http://localhost/", 200, 12L, true, null, FIXED_TIME)));
    }
}
