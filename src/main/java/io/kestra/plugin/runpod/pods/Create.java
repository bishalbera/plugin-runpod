package io.kestra.plugin.runpod.pods;

import com.fasterxml.jackson.core.JsonProcessingException;
import io.kestra.core.http.HttpRequest;
import io.kestra.core.http.HttpResponse;
import io.kestra.core.http.client.HttpClient;
import io.kestra.core.http.client.HttpClientRequestException;
import io.kestra.core.http.client.HttpClientResponseException;
import io.kestra.core.models.annotations.Example;
import io.kestra.core.models.annotations.Plugin;
import io.kestra.core.models.annotations.PluginProperty;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.RunnableTask;
import io.kestra.core.runners.RunContext;
import io.kestra.core.serializers.JacksonMapper;
import io.kestra.plugin.runpod.AbstractRunPodTask;
import io.kestra.plugin.runpod.models.Pod;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.ToString;
import lombok.experimental.SuperBuilder;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

@SuperBuilder
@ToString
@EqualsAndHashCode
@Getter
@NoArgsConstructor
@Schema(
    title = "Create a RunPod GPU Pod",
    description = "Creates a GPU Pod and optionally waits until its container is RUNNING. PROVISIONING and STARTING are pending; EXITED, ERROR, and TERMINATED end the wait with an error. Waiting requires pods:read in addition to pods:write. If waiting fails, the task attempts to terminate the created Pod and includes its ID in the error."
)
@Plugin(
    examples = {
        @Example(
            title = "Create a GPU Pod and clean it up after inspection",
            full = true,
            code = """
                id: runpod_create_pod
                namespace: company.team

                tasks:
                  - id: create_pod
                    type: io.kestra.plugin.runpod.pods.Create
                    apiKey: "{{ secret('RUNPOD_API_KEY') }}"
                    name: "training-{{ execution.id }}"
                    image: "runpod/pytorch:1.0.2-cu1281-torch280-ubuntu2404"
                    gpuType: "NVIDIA GeForce RTX 4090"
                    gpuCount: 1
                    waitForStatus: RUNNING
                    waitTimeout: PT10M
                  - id: log_status
                    type: io.kestra.plugin.core.log.Log
                    message: "Pod {{ outputs.create_pod.id }} was created with status {{ outputs.create_pod.status }}"

                finally:
                  - id: delete_pod
                    type: io.kestra.plugin.runpod.pods.Delete
                    runIf: "{{ outputs.create_pod is defined }}"
                    apiKey: "{{ secret('RUNPOD_API_KEY') }}"
                    podId: "{{ outputs.create_pod.id }}"
                """
        )
    }
)
public class Create extends AbstractRunPodTask implements RunnableTask<Pod> {
    private static final int MAX_POLL_ATTEMPTS = 5;

    @Schema(title = "Pod name", description = "Name to assign to the new Pod.")
    @NotNull
    @PluginProperty(group = "main")
    private Property<String> name;

    @Schema(title = "Container image", description = "Container image to run on the Pod.")
    @NotNull
    @PluginProperty(group = "main")
    private Property<String> image;

    @Schema(title = "GPU type", description = "RunPod GPU type identifier, sent as gpu.id.")
    @NotNull
    @PluginProperty(group = "main")
    private Property<String> gpuType;

    @Schema(title = "GPU count", description = "Number of GPUs, from 1 to 1024. Defaults to 1.")
    @NotNull
    @Builder.Default
    @PluginProperty(group = "main")
    private Property<Integer> gpuCount = Property.ofValue(1);

    @Schema(title = "Wait for status", description = "Optional status to wait for. Currently supports RUNNING only. Without this property, Create returns the initial Pod state.")
    @PluginProperty(group = "main")
    private Property<String> waitForStatus;

    @Schema(title = "Wait timeout", description = "Maximum time to wait for RUNNING, starting after the Pod is created. Defaults to 10 minutes.")
    @NotNull
    @Builder.Default
    @PluginProperty(group = "main")
    private Property<Duration> waitTimeout = Property.ofValue(Duration.ofMinutes(10));

    @Schema(title = "Poll interval", description = "Time between Pod status checks. Defaults to 5 seconds.")
    @NotNull
    @Builder.Default
    @PluginProperty(group = "main")
    private Property<Duration> pollInterval = Property.ofValue(Duration.ofSeconds(5));

    @Override
    public Pod run(RunContext runContext) throws Exception {
        String rName = requireRendered(runContext, name, String.class, "Pod name");
        String rImage = requireRendered(runContext, image, String.class, "Container image");
        String rGpuType = requireRendered(runContext, gpuType, String.class, "GPU type");
        int rGpuCount = requireRendered(runContext, gpuCount, Integer.class, "GPU count");

        if (rName.isBlank() || rImage.isBlank() || rGpuType.isBlank()) {
            throw new IllegalArgumentException("Pod name, container image, and GPU type must not be blank");
        }
        if (rGpuCount < 1 || rGpuCount > 1024) {
            throw new IllegalArgumentException("GPU count must be between 1 and 1024");
        }
        String rWaitForStatus = waitForStatus == null ? null : runContext.render(waitForStatus).as(String.class).orElse(null);
        if (rWaitForStatus != null && !"RUNNING".equals(rWaitForStatus)) {
            throw new IllegalArgumentException("waitForStatus currently supports RUNNING only");
        }
        Duration rTimeout = requireRendered(runContext, waitTimeout, Duration.class, "Wait timeout");
        Duration rPollInterval = requireRendered(runContext, pollInterval, Duration.class, "Poll interval");
        if (rTimeout.isZero() || rTimeout.isNegative() || rPollInterval.isZero() || rPollInterval.isNegative()) {
            throw new IllegalArgumentException("Wait timeout and poll interval must be positive");
        }
        long timeoutNanos = rTimeout.toNanos();
        long pollIntervalNanos = rPollInterval.toNanos();

        Map<String, Object> payload = Map.of(
            "name", rName,
            "image", rImage,
            "gpu", Map.of("id", rGpuType, "count", rGpuCount)
        );
        // A non-repeatable entity prevents the underlying HTTP client from replaying this billable POST on 503.
        HttpRequest.RequestBody body = HttpRequest.InputStreamRequestBody.builder()
            .content(new ByteArrayInputStream(JacksonMapper.ofJson().writeValueAsBytes(payload)))
            .contentType("application/json")
            .charset(StandardCharsets.UTF_8)
            .build();
        HttpRequest request = HttpRequest.builder()
            .method("POST")
            .uri(controlPlaneUri(runContext, "/v2/pods"))
            .addHeader("Accept", "application/json")
            .body(body)
            .build();

        try (HttpClient client = openClient(runContext, Duration.ofSeconds(30), true)) {
            HttpResponse<String> response = execute(client, request, String.class);
            int status = response.getStatus().getCode();
            if (status == 202) {
                throw new IllegalStateException("RunPod queued the create request (202); a queued request is not a created Pod");
            }
            if (status != 201) {
                String detail = switch (status) {
                    case 401 -> "Check the API key.";
                    case 403 -> "Check the API key's pods:write scope.";
                    case 429 -> "Check Retry-After before making another create request.";
                    default -> "If the request may have reached RunPod, check existing Pods before creating another.";
                };
                throw new HttpClientResponseException("RunPod Pod create failed (" + status + "). " + detail, response);
            }

            if (response.getBody() == null || response.getBody().isBlank()) {
                throw new IllegalStateException("RunPod returned an empty Pod create response");
            }
            Pod result;
            try {
                result = JacksonMapper.ofJson(false).readValue(response.getBody(), Pod.class);
            } catch (JsonProcessingException error) {
                throw new IllegalStateException("RunPod returned a malformed Pod create response", error);
            }
            if (result == null) {
                throw new IllegalStateException("RunPod returned an empty Pod create response");
            }
            if (result.getId() == null || result.getId().isBlank()) {
                throw new IllegalStateException("RunPod Pod create response is missing id");
            }

            runContext.logger().info("Created RunPod Pod {} with status {}", result.getId(), result.getStatus());
            if (rWaitForStatus == null) {
                return result;
            }
            try {
                Duration requestIdleTimeout = rTimeout.compareTo(Duration.ofSeconds(30)) < 0 ? rTimeout : Duration.ofSeconds(30);
                try (HttpClient pollingClient = openClient(runContext, requestIdleTimeout)) {
                    return awaitWithinTimeout(runContext, pollingClient, result, timeoutNanos, pollIntervalNanos);
                }
            } catch (Exception waitFailure) {
                boolean interrupted = waitFailure instanceof InterruptedException || Thread.currentThread().isInterrupted();
                if (interrupted) {
                    Thread.interrupted();
                }
                Exception cleanupFailure = null;
                try {
                    try (HttpClient cleanupClient = openClient(runContext, Duration.ofSeconds(30))) {
                        terminateCreatedPod(runContext, cleanupClient, result.getId());
                    }
                } catch (Exception error) {
                    cleanupFailure = error;
                    runContext.logger().error("Could not terminate RunPod Pod {} after readiness wait failed", result.getId(), error);
                } finally {
                    if (interrupted) {
                        Thread.currentThread().interrupt();
                    }
                }
                String cleanupResult = cleanupFailure == null ? "Pod termination succeeded" : "Pod termination failed";
                IllegalStateException error = new IllegalStateException(
                    "Created RunPod Pod " + result.getId() + " but waiting for RUNNING failed. " + cleanupResult + ".", waitFailure
                );
                if (cleanupFailure != null) {
                    error.addSuppressed(cleanupFailure);
                }
                throw error;
            }
        }
    }

    private Pod awaitWithinTimeout(RunContext runContext, HttpClient client, Pod created,
                                   long timeoutNanos, long pollIntervalNanos) throws Exception {
        // The core HTTP client can sleep on Retry-After internally, so its call must also have an outer deadline.
        ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
        Future<Pod> waiting = executor.submit(() -> awaitRunning(runContext, client, created, timeoutNanos, pollIntervalNanos));
        try {
            return waiting.get(timeoutNanos, TimeUnit.NANOSECONDS);
        } catch (TimeoutException error) {
            throw new IllegalStateException("Timed out waiting for Pod to become RUNNING", error);
        } catch (ExecutionException error) {
            if (error.getCause() instanceof Exception cause) {
                throw cause;
            }
            if (error.getCause() instanceof Error cause) {
                throw cause;
            }
            throw new IllegalStateException("Pod readiness wait failed", error.getCause());
        } finally {
            waiting.cancel(true);
            executor.shutdownNow();
        }
    }

    private Pod awaitRunning(RunContext runContext, HttpClient client, Pod created, long timeoutNanos, long pollIntervalNanos) throws Exception {
        String podId = created.getId();
        String encodedPodId = PodId.encodePathSegment(podId);
        long startedAt = nanoTime();
        Pod current = created;
        while (true) {
            switch (current.getStatus() == null ? "" : current.getStatus()) {
                case "RUNNING" -> { return current; }
                case "PROVISIONING", "STARTING" -> { }
                case "EXITED", "ERROR", "TERMINATED" -> throw new IllegalStateException("Pod entered terminal state " + current.getStatus());
                default -> throw new IllegalStateException("Pod has an unknown or missing status: " + current.getStatus());
            }

            pauseBeforeDeadline(Duration.ofNanos(pollIntervalNanos), startedAt, timeoutNanos, current.getStatus());
            current = pollPod(runContext, client, encodedPodId, startedAt, timeoutNanos, current.getStatus());
            if (current == null || !podId.equals(current.getId())) {
                throw new IllegalStateException("RunPod returned an empty or mismatched Pod while waiting for RUNNING");
            }
        }
    }

    private Pod pollPod(RunContext runContext, HttpClient client, String encodedPodId,
                        long startedAt, long timeoutNanos, String lastStatus) throws Exception {
        HttpRequest request = HttpRequest.builder()
            .method("GET")
            .uri(controlPlaneUri(runContext, "/v2/pods/" + encodedPodId))
            .addHeader("Accept", "application/json")
            .build();

        for (int attempt = 1; attempt <= MAX_POLL_ATTEMPTS; attempt++) {
            if (Thread.currentThread().isInterrupted()) {
                throw new InterruptedException("Pod readiness wait was interrupted");
            }
            Duration retryAfter = null;
            try {
                HttpResponse<Pod> response = execute(client, request, Pod.class);
                if (response.getStatus().getCode() != 200) {
                    throw new IllegalStateException("Unexpected RunPod Pod get response status: " + response.getStatus().getCode());
                }
                return response.getBody();
            } catch (HttpClientResponseException error) {
                if (Thread.currentThread().isInterrupted()) {
                    throw new InterruptedException("Pod readiness wait was interrupted");
                }
                int status = error.getResponse() == null ? 0 : error.getResponse().getStatus().getCode();
                if (status != 429 && status < 500) {
                    throw error;
                }
                if (status == 429 && error.getResponse().getHeaders() != null) {
                    String value = error.getResponse().getHeaders().firstValue("Retry-After").orElse(null);
                    if (value != null) {
                        try {
                            long seconds = Long.parseLong(value.trim());
                            if (seconds >= 0) {
                                retryAfter = Duration.ofSeconds(Math.min(seconds, Math.max(1L, timeoutNanos / 1_000_000_000L)));
                            }
                        } catch (NumberFormatException ignored) {
                            // Use exponential backoff when Retry-After is malformed.
                        }
                    }
                }
                if (attempt == MAX_POLL_ATTEMPTS) {
                    throw error;
                }
            } catch (HttpClientRequestException error) {
                if (Thread.currentThread().isInterrupted()) {
                    throw new InterruptedException("Pod readiness wait was interrupted");
                }
                if (attempt == MAX_POLL_ATTEMPTS) {
                    throw error;
                }
            } catch (RuntimeException error) {
                if (Thread.currentThread().isInterrupted()) {
                    throw new InterruptedException("Pod readiness wait was interrupted");
                }
                if (!(error.getCause() instanceof IOException) || attempt == MAX_POLL_ATTEMPTS) {
                    throw error;
                }
            }
            Duration delay = retryAfter == null ? Duration.ofSeconds(1L << (attempt - 1)) : retryAfter;
            pauseBeforeDeadline(delay.plus(retryJitter()), startedAt, timeoutNanos, lastStatus);
        }
        throw new IllegalStateException("RunPod Pod polling exhausted its retry attempts");
    }

    private void pauseBeforeDeadline(Duration delay, long startedAt, long timeoutNanos, String lastStatus) throws InterruptedException {
        long remainingNanos = timeoutNanos - (nanoTime() - startedAt);
        if (remainingNanos <= 0) {
            throw new IllegalStateException("Timed out waiting for Pod to become RUNNING; last status was " + lastStatus);
        }
        pause(Duration.ofNanos(Math.min(delay.toNanos(), remainingNanos)));
        if (nanoTime() - startedAt >= timeoutNanos) {
            throw new IllegalStateException("Timed out waiting for Pod to become RUNNING; last status was " + lastStatus);
        }
    }

    private void terminateCreatedPod(RunContext runContext, HttpClient client, String podId) throws Exception {
        HttpRequest request = HttpRequest.builder()
            .method("DELETE")
            .uri(controlPlaneUri(runContext, "/v2/pods/" + PodId.encodePathSegment(podId)))
            .addHeader("Accept", "application/json")
            .build();
        HttpResponse<String> response = execute(client, request, String.class);
        if (response.getStatus().getCode() != 204) {
            throw new IllegalStateException("Unexpected RunPod Pod cleanup response status: " + response.getStatus().getCode());
        }
        runContext.logger().info("Terminated RunPod Pod {} after readiness wait failed", podId);
    }

    protected long nanoTime() {
        return System.nanoTime();
    }

    protected void pause(Duration duration) throws InterruptedException {
        Thread.sleep(duration);
    }

    protected Duration retryJitter() {
        return Duration.ofMillis(ThreadLocalRandom.current().nextLong(1000));
    }
}
