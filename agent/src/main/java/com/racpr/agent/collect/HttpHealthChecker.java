package com.racpr.agent.collect;

import com.racpr.common.model.HealthCheckResult;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

/**
 * Checks application-level HTTP health targets using {@link HttpClient} with per-target timeouts.
 * Expected failures (timeouts, connection refusals, malformed URLs) return an unhealthy result
 * rather than throwing.
 */
public class HttpHealthChecker implements HealthChecker {

    private final HttpClient httpClient;
    private final Clock clock;

    public HttpHealthChecker(Clock clock) {
        this(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build(), clock);
    }

    public HttpHealthChecker(HttpClient httpClient, Clock clock) {
        this.httpClient = Objects.requireNonNull(httpClient, "httpClient must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    @Override
    public HealthCheckResult check(HealthTarget target) {
        Objects.requireNonNull(target, "target must not be null");
        Instant checkedAt = clock.instant();

        if (target.timeoutMs() <= 0) {
            return unhealthy(target, null, 0L, "timeoutMs must be positive", checkedAt);
        }

        HttpRequest request;
        try {
            request = buildRequest(target);
        } catch (IllegalArgumentException e) {
            String message = e.getMessage() != null ? e.getMessage() : "Invalid URL";
            return unhealthy(target, null, 0L, message, checkedAt);
        }

        long startNanos = System.nanoTime();
        try {
            HttpResponse<Void> response = httpClient.send(request, HttpResponse.BodyHandlers.discarding());
            long latencyMs = elapsedMillis(startNanos);
            int status = response.statusCode();
            boolean healthy = status >= 200 && status < 300;
            String errorMessage = healthy ? null : "HTTP " + status;
            return new HealthCheckResult(
                    target.name(),
                    target.url(),
                    status,
                    latencyMs,
                    healthy,
                    errorMessage,
                    clock.instant());
        } catch (HttpTimeoutException e) {
            long latencyMs = elapsedMillis(startNanos);
            String message = nonBlankMessage(e, "Request timed out");
            return unhealthy(target, null, latencyMs, message, clock.instant());
        } catch (IOException e) {
            long latencyMs = elapsedMillis(startNanos);
            String message = nonBlankMessage(e, e.getClass().getSimpleName());
            return unhealthy(target, null, latencyMs, message, clock.instant());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            long latencyMs = elapsedMillis(startNanos);
            return unhealthy(target, null, latencyMs, "Health check interrupted", clock.instant());
        }
    }

    private static HttpRequest buildRequest(HealthTarget target) {
        if (target.url() == null || target.url().isBlank()) {
            throw new IllegalArgumentException("URL must not be blank");
        }
        URI uri = URI.create(target.url().trim());
        String scheme = uri.getScheme();
        if (scheme == null || (!scheme.equalsIgnoreCase("http") && !scheme.equalsIgnoreCase("https"))) {
            throw new IllegalArgumentException("Unsupported URL scheme: " + scheme);
        }
        if (uri.getHost() == null || uri.getHost().isBlank()) {
            throw new IllegalArgumentException("URL must include a host");
        }
        return HttpRequest.newBuilder(uri)
                .timeout(Duration.ofMillis(target.timeoutMs()))
                .GET()
                .build();
    }

    private static long elapsedMillis(long startNanos) {
        return Math.max(0L, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos));
    }

    private static String nonBlankMessage(Throwable t, String fallback) {
        String msg = t.getMessage();
        return (msg != null && !msg.isBlank()) ? msg : fallback;
    }

    private static HealthCheckResult unhealthy(
            HealthTarget target,
            Integer httpStatus,
            long latencyMs,
            String errorMessage,
            Instant checkedAt) {
        return new HealthCheckResult(
                target.name(),
                target.url(),
                httpStatus,
                latencyMs,
                false,
                errorMessage,
                checkedAt);
    }
}
