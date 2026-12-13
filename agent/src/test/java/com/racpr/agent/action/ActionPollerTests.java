package com.racpr.agent.action;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.racpr.common.model.ActionCommand;
import com.racpr.common.model.ActionResult;
import com.racpr.common.model.ActionType;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ActionPollerTests {

    private static final Instant FINISHED_AT = Instant.parse("2026-12-06T16:00:00Z");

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
    void pollsTwoCommandsAndPostsTwoResultsWithExpectedPathsAndJson() throws Exception {
        List<ActionCommand> pending = List.of(
                new ActionCommand("act-1", "vm-1", ActionType.START_SERVICE, "mysql", Duration.ofSeconds(10)),
                new ActionCommand("act-2", "vm-1", ActionType.RESTART_SERVICE, "apache2", Duration.ofSeconds(15)));

        List<String> getPaths = new CopyOnWriteArrayList<>();
        List<PostedRequest> posted = new CopyOnWriteArrayList<>();

        startServer(200, objectMapper.writeValueAsString(pending), getPaths, posted, false);

        ActionExecutor executor = command -> new ActionResult(
                command.actionId(), true, "ok:" + command.targetService(), 25L, FINISHED_AT);

        ActionPoller poller = new ActionPoller(
                RestClient.builder(), baseUrl(), "vm-1", executor, objectMapper);

        List<ActionResult> results = poller.pollOnce();

        assertEquals(2, results.size());
        assertEquals(List.of("/api/v1/agents/vm-1/actions/pending"), getPaths);
        assertEquals(2, posted.size());

        assertEquals("/api/v1/actions/act-1/result", posted.get(0).path());
        assertTrue(posted.get(0).body().contains("\"actionId\":\"act-1\""));
        assertTrue(posted.get(0).body().contains("\"success\":true"));
        assertTrue(posted.get(0).body().contains("\"finishedAt\":\"2026-12-06T16:00:00Z\""));

        assertEquals("/api/v1/actions/act-2/result", posted.get(1).path());
        assertTrue(posted.get(1).body().contains("\"actionId\":\"act-2\""));
        assertTrue(posted.get(1).body().contains("\"finishedAt\":\"2026-12-06T16:00:00Z\""));
    }

    @Test
    void handlesEmptyPendingListWithoutPostingResults() throws Exception {
        List<String> getPaths = new CopyOnWriteArrayList<>();
        List<PostedRequest> posted = new CopyOnWriteArrayList<>();

        startServer(200, "[]", getPaths, posted, false);

        ActionExecutor executor = command -> {
            throw new AssertionError("Executor should not be called for empty list");
        };

        ActionPoller poller = new ActionPoller(
                RestClient.builder(), baseUrl(), "vm-1", executor, objectMapper);

        List<ActionResult> results = poller.pollOnce();

        assertTrue(results.isEmpty());
        assertEquals(List.of("/api/v1/agents/vm-1/actions/pending"), getPaths);
        assertTrue(posted.isEmpty());
    }

    @Test
    void handles500ResponseWithoutThrowing() throws Exception {
        List<String> getPaths = new CopyOnWriteArrayList<>();
        List<PostedRequest> posted = new CopyOnWriteArrayList<>();

        startServer(500, "internal error", getPaths, posted, false);

        ActionExecutor executor = command -> {
            throw new AssertionError("Executor should not be called on 500");
        };

        ActionPoller poller = new ActionPoller(
                RestClient.builder(), baseUrl(), "vm-1", executor, objectMapper);

        List<ActionResult> results = poller.pollOnce();

        assertTrue(results.isEmpty());
        assertTrue(posted.isEmpty());
    }

    @Test
    void handlesClosedPortWithoutThrowing() throws Exception {
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            closedPort = socket.getLocalPort();
        }

        ActionExecutor executor = command -> {
            throw new AssertionError("Executor should not be called on closed port");
        };

        ActionPoller poller = new ActionPoller(
                RestClient.builder(),
                "http://127.0.0.1:" + closedPort,
                "vm-1",
                executor,
                objectMapper,
                Duration.ofMillis(500),
                Duration.ofMillis(500));

        List<ActionResult> results = poller.pollOnce();

        assertTrue(results.isEmpty());
    }

    @Test
    void failedResultPostDoesNotStopNextCommand() throws Exception {
        List<ActionCommand> pending = List.of(
                new ActionCommand("act-1", "vm-1", ActionType.START_SERVICE, "mysql", Duration.ofSeconds(10)),
                new ActionCommand("act-2", "vm-1", ActionType.RESTART_SERVICE, "apache2", Duration.ofSeconds(10)));

        List<String> getPaths = new CopyOnWriteArrayList<>();
        List<PostedRequest> posted = new CopyOnWriteArrayList<>();

        startServer(200, objectMapper.writeValueAsString(pending), getPaths, posted, true);

        ActionExecutor executor = command -> new ActionResult(
                command.actionId(), true, "executed", 10L, FINISHED_AT);

        ActionPoller poller = new ActionPoller(
                RestClient.builder(), baseUrl(), "vm-1", executor, objectMapper);

        List<ActionResult> results = poller.pollOnce();

        assertEquals(2, results.size());
        assertEquals(2, posted.size());
        assertEquals("/api/v1/actions/act-1/result", posted.get(0).path());
        assertEquals("/api/v1/actions/act-2/result", posted.get(1).path());
    }

    @Test
    void sendsAgentTokenHeaderOnPendingGetAndResultPostOnlyWhenConfigured() throws Exception {
        List<ActionCommand> pending = List.of(
                new ActionCommand("act-tok", "vm-1", ActionType.START_SERVICE, "mysql", Duration.ofSeconds(10)));
        List<String> getTokens = new CopyOnWriteArrayList<>();
        List<String> postTokens = new CopyOnWriteArrayList<>();

        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        serverExecutor = Executors.newCachedThreadPool();
        server.setExecutor(serverExecutor);
        String bodyJson = objectMapper.writeValueAsString(pending);

        server.createContext("/", exchange -> {
            String headerValue = exchange.getRequestHeaders().getFirst("X-Agent-Token");
            String tokenMarker = headerValue != null ? headerValue : "<ABSENT>";
            if ("GET".equalsIgnoreCase(exchange.getRequestMethod())) {
                getTokens.add(tokenMarker);
                byte[] bytes = bodyJson.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(bytes);
                }
            } else {
                postTokens.add(tokenMarker);
                try (InputStream in = exchange.getRequestBody()) {
                    in.readAllBytes();
                }
                exchange.sendResponseHeaders(200, -1);
                exchange.close();
            }
        });
        server.start();

        ActionExecutor executor = command -> new ActionResult(
                command.actionId(), true, "ok", 5L, FINISHED_AT);

        ActionPoller withToken = new ActionPoller(
                RestClient.builder(), baseUrl(), "vm-1", executor, objectMapper, "poller-secret-99");
        withToken.pollOnce();
        assertEquals(List.of("poller-secret-99"), getTokens);
        assertEquals(List.of("poller-secret-99"), postTokens);

        getTokens.clear();
        postTokens.clear();

        ActionPoller withoutToken = new ActionPoller(
                RestClient.builder(), baseUrl(), "vm-1", executor, objectMapper, "");
        withoutToken.pollOnce();
        assertEquals(List.of("<ABSENT>"), getTokens);
        assertEquals(List.of("<ABSENT>"), postTokens);
    }

    private void startServer(
            int getStatus,
            String getBody,
            List<String> getPaths,
            List<PostedRequest> posted,
            boolean failFirstPost) throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        serverExecutor = Executors.newCachedThreadPool();
        server.setExecutor(serverExecutor);
        AtomicInteger postCount = new AtomicInteger(0);

        server.createContext("/", exchange -> {
            String method = exchange.getRequestMethod();
            String path = exchange.getRequestURI().getPath();
            if ("GET".equalsIgnoreCase(method)) {
                getPaths.add(path);
                byte[] bytes = getBody.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(getStatus, bytes.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(bytes);
                }
            } else if ("POST".equalsIgnoreCase(method)) {
                String body;
                try (InputStream in = exchange.getRequestBody()) {
                    body = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                }
                posted.add(new PostedRequest(path, body));
                int call = postCount.incrementAndGet();
                int responseStatus = (failFirstPost && call == 1) ? 500 : 200;
                exchange.sendResponseHeaders(responseStatus, -1);
                exchange.close();
            } else {
                exchange.sendResponseHeaders(405, -1);
                exchange.close();
            }
        });
        server.start();
    }

    private String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private record PostedRequest(String path, String body) {
    }
}
