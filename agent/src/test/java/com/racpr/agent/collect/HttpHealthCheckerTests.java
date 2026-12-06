package com.racpr.agent.collect;

import com.racpr.common.model.HealthCheckResult;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HttpHealthCheckerTests {

    private static final Instant FIXED_NOW = Instant.parse("2026-12-06T12:45:00Z");
    private static final Clock FIXED_CLOCK = Clock.fixed(FIXED_NOW, ZoneOffset.UTC);

    private final HttpHealthChecker checker = new HttpHealthChecker(FIXED_CLOCK);
    private HttpServer server;
    private ExecutorService serverExecutor;

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
        if (serverExecutor != null) {
            serverExecutor.shutdownNow();
        }
    }

    @Test
    void returnsHealthyOnHttp200() throws IOException {
        startServer("/health", 200, "ok", 0);
        String url = baseUrl() + "/health";

        HealthCheckResult result = checker.check(new HealthTarget("website", url, 2000));

        assertEquals("website", result.targetName());
        assertEquals(url, result.url());
        assertEquals(200, result.httpStatus());
        assertTrue(result.healthy());
        assertNull(result.errorMessage());
        assertTrue(result.latencyMs() >= 0);
        assertEquals(FIXED_NOW, result.checkedAt());
    }

    @Test
    void returnsUnhealthyOnHttp500() throws IOException {
        startServer("/health", 500, "db error", 0);
        String url = baseUrl() + "/health";

        HealthCheckResult result = checker.check(new HealthTarget("website", url, 2000));

        assertEquals(500, result.httpStatus());
        assertFalse(result.healthy());
        assertNotNull(result.errorMessage());
        assertTrue(result.errorMessage().contains("500"));
        assertTrue(result.latencyMs() >= 0);
        assertEquals(FIXED_NOW, result.checkedAt());
    }

    @Test
    void returnsUnhealthyWithNullStatusOnSlowResponseTimeout() throws IOException {
        startServer("/slow", 200, "too late", 600);
        String url = baseUrl() + "/slow";

        HealthCheckResult result = checker.check(new HealthTarget("website", url, 100));

        assertNull(result.httpStatus());
        assertFalse(result.healthy());
        assertNotNull(result.errorMessage());
        assertFalse(result.errorMessage().isBlank());
        assertTrue(result.latencyMs() >= 50);
        assertEquals(FIXED_NOW, result.checkedAt());
    }

    @Test
    void returnsUnhealthyWithNullStatusOnConnectionRefused() throws IOException {
        int unusedPort;
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            unusedPort = socket.getLocalPort();
        }
        String url = "http://127.0.0.1:" + unusedPort + "/health";

        HealthCheckResult result = checker.check(new HealthTarget("website", url, 1000));

        assertNull(result.httpStatus());
        assertFalse(result.healthy());
        assertNotNull(result.errorMessage());
        assertFalse(result.errorMessage().isBlank());
        assertTrue(result.latencyMs() >= 0);
        assertEquals(FIXED_NOW, result.checkedAt());
    }

    @Test
    void returnsUnhealthyWithoutThrowingOnBadUrl() {
        HealthCheckResult result = checker.check(new HealthTarget("bad", "not a valid url", 1000));

        assertNull(result.httpStatus());
        assertFalse(result.healthy());
        assertNotNull(result.errorMessage());
        assertFalse(result.errorMessage().isBlank());
        assertEquals(FIXED_NOW, result.checkedAt());
    }

    private void startServer(String path, int statusCode, String body, long delayMs) throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        serverExecutor = Executors.newCachedThreadPool();
        server.setExecutor(serverExecutor);
        server.createContext(path, exchange -> {
            if (delayMs > 0) {
                try {
                    Thread.sleep(delayMs);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            try (exchange) {
                exchange.sendResponseHeaders(statusCode, bytes.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(bytes);
                }
            } catch (IOException ignored) {
                // Client may have already closed the connection on timeout.
            }
        });
        server.start();
    }

    private String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }
}
