package com.racpr.agent.action;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.racpr.common.model.ActionCommand;
import com.racpr.common.model.ActionResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CancellationException;

/**
 * Polls the controller for pending {@link ActionCommand}s, executes them via {@link ActionExecutor},
 * and posts each {@link ActionResult} back to {@code /api/v1/actions/{actionId}/result}.
 */
public class ActionPoller {

    public static final String AGENT_TOKEN_HEADER = "X-Agent-Token";

    private static final Logger log = LoggerFactory.getLogger(ActionPoller.class);
    private static final Duration DEFAULT_CONNECT_TIMEOUT = Duration.ofSeconds(3);
    private static final Duration DEFAULT_READ_TIMEOUT = Duration.ofSeconds(5);
    private static final TypeReference<List<ActionCommand>> COMMAND_LIST_TYPE = new TypeReference<>() {
    };

    private final RestClient restClient;
    private final String hostId;
    private final ActionExecutor actionExecutor;
    private final ObjectMapper objectMapper;
    private final String agentToken;

    public ActionPoller(
            RestClient.Builder restClientBuilder,
            String controllerUrl,
            String hostId,
            ActionExecutor actionExecutor,
            ObjectMapper objectMapper) {
        this(
                restClientBuilder,
                controllerUrl,
                hostId,
                actionExecutor,
                objectMapper,
                DEFAULT_CONNECT_TIMEOUT,
                DEFAULT_READ_TIMEOUT,
                null);
    }

    public ActionPoller(
            RestClient.Builder restClientBuilder,
            String controllerUrl,
            String hostId,
            ActionExecutor actionExecutor,
            ObjectMapper objectMapper,
            String agentToken) {
        this(
                restClientBuilder,
                controllerUrl,
                hostId,
                actionExecutor,
                objectMapper,
                DEFAULT_CONNECT_TIMEOUT,
                DEFAULT_READ_TIMEOUT,
                agentToken);
    }

    public ActionPoller(
            RestClient.Builder restClientBuilder,
            String controllerUrl,
            String hostId,
            ActionExecutor actionExecutor,
            ObjectMapper objectMapper,
            Duration connectTimeout,
            Duration readTimeout) {
        this(
                restClientBuilder,
                controllerUrl,
                hostId,
                actionExecutor,
                objectMapper,
                connectTimeout,
                readTimeout,
                null);
    }

    public ActionPoller(
            RestClient.Builder restClientBuilder,
            String controllerUrl,
            String hostId,
            ActionExecutor actionExecutor,
            ObjectMapper objectMapper,
            Duration connectTimeout,
            Duration readTimeout,
            String agentToken) {
        Objects.requireNonNull(restClientBuilder, "restClientBuilder must not be null");
        if (controllerUrl == null || controllerUrl.isBlank()) {
            throw new IllegalArgumentException("controllerUrl must not be blank");
        }
        if (hostId == null || hostId.isBlank()) {
            throw new IllegalArgumentException("hostId must not be blank");
        }
        this.hostId = hostId;
        this.actionExecutor = Objects.requireNonNull(actionExecutor, "actionExecutor must not be null");
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper must not be null");
        Objects.requireNonNull(connectTimeout, "connectTimeout must not be null");
        Objects.requireNonNull(readTimeout, "readTimeout must not be null");
        this.agentToken = (agentToken != null && !agentToken.isBlank()) ? agentToken : null;

        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(connectTimeout)
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(readTimeout);

        String baseUrl = controllerUrl.endsWith("/")
                ? controllerUrl.substring(0, controllerUrl.length() - 1)
                : controllerUrl;

        this.restClient = restClientBuilder
                .baseUrl(baseUrl)
                .requestFactory(requestFactory)
                .build();
    }

    public List<ActionResult> pollOnce() {
        List<ActionCommand> commands = fetchPendingCommands();
        if (commands.isEmpty()) {
            return List.of();
        }

        List<ActionResult> results = new java.util.ArrayList<>(commands.size());
        for (ActionCommand command : commands) {
            ActionResult result = actionExecutor.execute(command);
            results.add(result);
            postResultQuietly(result);
        }
        return List.copyOf(results);
    }

    private List<ActionCommand> fetchPendingCommands() {
        try {
            String body = restClient.get()
                    .uri("/api/v1/agents/{hostId}/actions/pending", hostId)
                    .headers(headers -> {
                        if (agentToken != null) {
                            headers.set(AGENT_TOKEN_HEADER, agentToken);
                        }
                    })
                    .retrieve()
                    .body(String.class);
            if (body == null || body.isBlank()) {
                return List.of();
            }
            List<ActionCommand> commands = objectMapper.readValue(body, COMMAND_LIST_TYPE);
            return commands != null ? commands : List.of();
        } catch (RestClientException | CancellationException | JsonProcessingException e) {
            log.warn("Failed to poll pending actions for host {}: {}", hostId, e.getMessage());
            return List.of();
        }
    }

    private void postResultQuietly(ActionResult result) {
        String jsonPayload;
        try {
            jsonPayload = objectMapper.writeValueAsString(result);
        } catch (JsonProcessingException e) {
            log.warn("Failed to serialize ActionResult for actionId {}: {}", result.actionId(), e.getMessage());
            return;
        }

        try {
            restClient.post()
                    .uri("/api/v1/actions/{actionId}/result", result.actionId())
                    .headers(headers -> {
                        if (agentToken != null) {
                            headers.set(AGENT_TOKEN_HEADER, agentToken);
                        }
                    })
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(jsonPayload)
                    .retrieve()
                    .toBodilessEntity();
        } catch (RestClientException | CancellationException e) {
            log.warn("Failed to post ActionResult for actionId {}: {}", result.actionId(), e.getMessage());
        }
    }
}
