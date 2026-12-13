package com.racpr.agent.report;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.racpr.common.model.TelemetrySnapshot;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.CancellationException;

/**
 * Sends {@link TelemetrySnapshot} payloads to the controller via {@code POST /api/v1/telemetry}.
 * Never throws on network errors or non-2xx responses.
 */
public class RestTelemetrySender implements TelemetrySender {

    public static final String AGENT_TOKEN_HEADER = "X-Agent-Token";

    private static final Logger log = LoggerFactory.getLogger(RestTelemetrySender.class);
    private static final Duration DEFAULT_CONNECT_TIMEOUT = Duration.ofSeconds(3);
    private static final Duration DEFAULT_READ_TIMEOUT = Duration.ofSeconds(5);

    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final String agentToken;

    public RestTelemetrySender(
            RestClient.Builder restClientBuilder,
            String controllerUrl,
            ObjectMapper objectMapper) {
        this(restClientBuilder, controllerUrl, objectMapper, DEFAULT_CONNECT_TIMEOUT, DEFAULT_READ_TIMEOUT, null);
    }

    public RestTelemetrySender(
            RestClient.Builder restClientBuilder,
            String controllerUrl,
            ObjectMapper objectMapper,
            String agentToken) {
        this(restClientBuilder, controllerUrl, objectMapper, DEFAULT_CONNECT_TIMEOUT, DEFAULT_READ_TIMEOUT, agentToken);
    }

    public RestTelemetrySender(
            RestClient.Builder restClientBuilder,
            String controllerUrl,
            ObjectMapper objectMapper,
            Duration connectTimeout,
            Duration readTimeout) {
        this(restClientBuilder, controllerUrl, objectMapper, connectTimeout, readTimeout, null);
    }

    public RestTelemetrySender(
            RestClient.Builder restClientBuilder,
            String controllerUrl,
            ObjectMapper objectMapper,
            Duration connectTimeout,
            Duration readTimeout,
            String agentToken) {
        Objects.requireNonNull(restClientBuilder, "restClientBuilder must not be null");
        if (controllerUrl == null || controllerUrl.isBlank()) {
            throw new IllegalArgumentException("controllerUrl must not be blank");
        }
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

    @Override
    public SendOutcome send(TelemetrySnapshot snapshot) {
        Objects.requireNonNull(snapshot, "snapshot must not be null");

        String jsonPayload;
        try {
            jsonPayload = objectMapper.writeValueAsString(snapshot);
        } catch (JsonProcessingException e) {
            log.warn("Failed to serialize telemetry snapshot for host {}: {}", snapshot.hostId(), e.getMessage());
            return SendOutcome.REJECTED;
        }

        try {
            restClient.post()
                    .uri("/api/v1/telemetry")
                    .headers(headers -> {
                        if (agentToken != null) {
                            headers.set(AGENT_TOKEN_HEADER, agentToken);
                        }
                    })
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(jsonPayload)
                    .retrieve()
                    .toBodilessEntity();
            return SendOutcome.SENT;
        } catch (RestClientResponseException e) {
            log.warn("Controller rejected telemetry with HTTP {}: {}", e.getStatusCode().value(), e.getMessage());
            return SendOutcome.REJECTED;
        } catch (ResourceAccessException | CancellationException e) {
            log.warn("Controller unreachable when sending telemetry: {}", e.getMessage());
            return SendOutcome.UNREACHABLE;
        } catch (RestClientException e) {
            log.warn("Error sending telemetry to controller: {}", e.getMessage());
            return SendOutcome.UNREACHABLE;
        }
    }
}
