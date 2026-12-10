package io.kestra.plugin.runpod.pods;

import com.fasterxml.jackson.core.JsonProcessingException;
import io.kestra.core.http.HttpRequest;
import io.kestra.core.http.HttpResponse;
import io.kestra.core.http.client.HttpClient;
import io.kestra.core.http.client.HttpClientResponseException;
import io.kestra.core.models.annotations.Example;
import io.kestra.core.models.annotations.Plugin;
import io.kestra.core.models.annotations.PluginProperty;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.RunnableTask;
import io.kestra.core.runners.RunContext;
import io.kestra.core.serializers.JacksonMapper;
import io.kestra.plugin.runpod.AbstractRunPodTask;
import io.kestra.plugin.runpod.ResourceId;
import io.kestra.plugin.runpod.RunPodWait;
import io.kestra.plugin.runpod.models.Pod;
import io.kestra.plugin.runpod.models.PodWaitStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.ToString;
import lombok.experimental.SuperBuilder;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;

@SuperBuilder
@ToString
@EqualsAndHashCode
@Getter
@NoArgsConstructor
@Schema(
    title = "Create a RunPod GPU Pod",
    description = """
        Creates a GPU Pod and optionally waits until its container is RUNNING. PROVISIONING and STARTING are pending; EXITED, ERROR, and TERMINATED end the wait with an error. Waiting requires pods:read in addition to pods:write. If waiting fails, the task attempts to terminate the created Pod and includes its ID in the error.
        """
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

    @Schema(title = "GPU count", description = """
        Number of GPUs, from 1 to 1024. Defaults to 1.
        """)
    @NotNull
    @Builder.Default
    @PluginProperty(group = "main")
    private Property<Integer> gpuCount = Property.ofValue(1);

    @Schema(title = "Network volume ID", description = """
        Optional existing network volume to mount on the Pod. The volume must be in the Pod's data center.
        """)
    @PluginProperty(group = "main")
    private Property<String> networkVolumeId;

    @Schema(title = "Network volume mount path", description = """
        Container path for the network volume. Defaults to /workspace when networkVolumeId is set.
        """)
    @NotNull
    @Builder.Default
    @PluginProperty(group = "main")
    private Property<String> networkVolumeMountPath = Property.ofValue("/workspace");

    @Schema(title = "Environment variables", description = """
        Optional container environment variables. Values may contain secrets and are sent to RunPod during creation.
        """)
    @PluginProperty(secret = true, group = "main")
    @ToString.Exclude
    private Property<Map<String, String>> env;

    @Schema(title = "Exposed ports", description = "Optional container ports in RunPod's port/protocol format, such as 8888/http or 22/tcp.")
    @PluginProperty(group = "main")
    private Property<List<String>> ports;

    @Schema(title = "Wait for status", description = """
        Optional status to wait for. Currently supports RUNNING only. Without this property, Create returns the initial Pod state.
        """)
    @PluginProperty(group = "execution")
    private Property<PodWaitStatus> waitForStatus;

    @Schema(title = "Wait timeout", description = """
        Maximum time to wait for RUNNING, starting after the Pod is created. Defaults to 10 minutes.
        """)
    @NotNull
    @Builder.Default
    @PluginProperty(group = "execution")
    private Property<Duration> waitTimeout = Property.ofValue(Duration.ofMinutes(10));

    @Schema(title = "Poll interval", description = """
        Time between Pod status checks. Defaults to 5 seconds.
        """)
    @NotNull
    @Builder.Default
    @PluginProperty(group = "execution")
    private Property<Duration> pollInterval = Property.ofValue(Duration.ofSeconds(5));

    @Override
    public Pod run(RunContext runContext) throws Exception {
        String rName = requireRendered(runContext, name, String.class, "Pod name");
        String rImage = requireRendered(runContext, image, String.class, "Container image");
        String rGpuType = requireRendered(runContext, gpuType, String.class, "GPU type");
        int rGpuCount = requireRendered(runContext, gpuCount, Integer.class, "GPU count");
        String rNetworkVolumeId = networkVolumeId == null ? null : runContext.render(networkVolumeId).as(String.class).orElse(null);
        String rNetworkVolumeMountPath = requireRendered(runContext, networkVolumeMountPath, String.class, "Network volume mount path");
        Map<String, String> rEnv = env == null ? null : runContext.render(env).asMap(String.class, String.class);
        List<String> rPorts = ports == null ? null : runContext.render(ports).asList(String.class);

        if (rName.isBlank() || rImage.isBlank() || rGpuType.isBlank()) {
            throw new IllegalArgumentException("Pod name, container image, and GPU type must not be blank");
        }
        if (rGpuCount < 1 || rGpuCount > 1024) {
            throw new IllegalArgumentException("GPU count must be between 1 and 1024");
        }
        if (rNetworkVolumeId != null && rNetworkVolumeId.isBlank()) {
            throw new IllegalArgumentException("Network volume ID must not be blank");
        }
        if (rNetworkVolumeId != null && (rNetworkVolumeMountPath.isBlank() || !rNetworkVolumeMountPath.startsWith("/"))) {
            throw new IllegalArgumentException("Network volume mount path must be an absolute path");
        }
        if (rEnv != null && rEnv.keySet().stream().anyMatch(key -> key == null || key.isBlank())) {
            throw new IllegalArgumentException("Environment variable names must not be blank");
        }
        if (rPorts != null && rPorts.stream().anyMatch(port -> port == null || port.isBlank())) {
            throw new IllegalArgumentException("Exposed ports must not be blank");
        }
        PodWaitStatus rWaitForStatus = waitForStatus == null ? null : runContext.render(waitForStatus).as(PodWaitStatus.class).orElse(null);
        Duration rTimeout = requireRendered(runContext, waitTimeout, Duration.class, "Wait timeout");
        Duration rPollInterval = requireRendered(runContext, pollInterval, Duration.class, "Poll interval");
        if (rTimeout.isZero() || rTimeout.isNegative() || rPollInterval.isZero() || rPollInterval.isNegative()) {
            throw new IllegalArgumentException("Wait timeout and poll interval must be positive");
        }
        long timeoutNanos = rTimeout.toNanos();
        long pollIntervalNanos = rPollInterval.toNanos();

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("name", rName);
        payload.put("image", rImage);
        payload.put("gpu", Map.of("id", rGpuType, "count", rGpuCount));
        if (rNetworkVolumeId != null) {
            payload.put("mounts", Map.of("network", List.of(Map.of(
                "volumeId", rNetworkVolumeId, "path", rNetworkVolumeMountPath))));
        }
        if (rEnv != null) {
            payload.put("env", rEnv);
        }
        if (rPorts != null) {
            payload.put("ports", rPorts);
        }
        HttpRequest request = HttpRequest.builder()
            .method("POST")
            .uri(controlPlaneUri(runContext, "/v2/pods"))
            .addHeader("Accept", "application/json")
            .body(nonRepeatableJsonBody(payload))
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
            String createdPodId = result.getId();
            registerCancellation(() -> {
                try (HttpClient cleanupClient = openClient(runContext, Duration.ofSeconds(30))) {
                    terminateCreatedPod(runContext, cleanupClient, createdPodId);
                    runContext.logger().info("Terminated RunPod Pod {} after cancellation", createdPodId);
                    return null;
                } catch (Exception error) {
                    runContext.logger().error("Could not terminate RunPod Pod {} after cancellation", createdPodId, error);
                    throw error;
                }
            });
            try {
                Duration requestIdleTimeout = rTimeout.compareTo(Duration.ofSeconds(30)) < 0 ? rTimeout : Duration.ofSeconds(30);
                try (HttpClient pollingClient = openClient(runContext, requestIdleTimeout)) {
                    Pod ready = awaitWithinTimeout(runContext, pollingClient, result, timeoutNanos, pollIntervalNanos);
                    clearCancellation();
                    return ready;
                }
            } catch (Exception waitFailure) {
                boolean interrupted = waitFailure instanceof InterruptedException || Thread.currentThread().isInterrupted();
                if (interrupted) {
                    Thread.interrupted();
                }
                Exception cleanupFailure = null;
                Callable<Void> cleanup = claimCancellation();
                try {
                    if (cleanup != null) {
                        cleanup.call();
                    }
                } catch (Exception error) {
                    cleanupFailure = error;
                    runContext.logger().error("Could not terminate RunPod Pod {} after readiness wait failed", result.getId(), error);
                } finally {
                    if (interrupted) {
                        Thread.currentThread().interrupt();
                    }
                }
                String cleanupResult = cleanup == null ? "Pod termination was already requested" :
                    cleanupFailure == null ? "Pod termination succeeded" : "Pod termination failed";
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
        return RunPodWait.withHardDeadline(timeoutNanos, "Timed out waiting for Pod to become RUNNING",
            () -> awaitRunning(runContext, client, created, timeoutNanos, pollIntervalNanos));
    }

    private Pod awaitRunning(RunContext runContext, HttpClient client, Pod created, long timeoutNanos, long pollIntervalNanos) throws Exception {
        String podId = created.getId();
        String encodedPodId = ResourceId.encodePathSegment(podId, "Pod");
        long startedAt = System.nanoTime();
        Pod current = created;
        while (true) {
            if (isCancellationRequested()) {
                throw new InterruptedException("Pod readiness wait was cancelled");
            }
            switch (current.getStatus() == null ? "" : current.getStatus()) {
                case "RUNNING" -> { return current; }
                case "PROVISIONING", "STARTING" -> { }
                case "EXITED", "ERROR", "TERMINATED" -> throw new IllegalStateException("Pod entered terminal state " + current.getStatus());
                default -> throw new IllegalStateException("Pod has an unknown or missing status: " + current.getStatus());
            }

            RunPodWait.pauseBeforeDeadline(Duration.ofNanos(pollIntervalNanos), startedAt, timeoutNanos,
                "Timed out waiting for Pod to become RUNNING; last status was " + current.getStatus());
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

        return RunPodWait.retryGet(() -> {
            HttpResponse<Pod> response = execute(client, request, Pod.class);
            if (response.getStatus().getCode() != 200) {
                throw new IllegalStateException("Unexpected RunPod Pod get response status: " + response.getStatus().getCode());
            }
            return response.getBody();
        }, startedAt, timeoutNanos, "Timed out waiting for Pod to become RUNNING; last status was " + lastStatus);
    }

    private void terminateCreatedPod(RunContext runContext, HttpClient client, String podId) throws Exception {
        HttpRequest request = HttpRequest.builder()
            .method("DELETE")
            .uri(controlPlaneUri(runContext, "/v2/pods/" + ResourceId.encodePathSegment(podId, "Pod")))
            .addHeader("Accept", "application/json")
            .build();
        HttpResponse<String> response = execute(client, request, String.class);
        if (response.getStatus().getCode() != 204) {
            throw new IllegalStateException("Unexpected RunPod Pod cleanup response status: " + response.getStatus().getCode());
        }
        runContext.logger().info("Terminated RunPod Pod {} after readiness wait failed", podId);
    }

}
