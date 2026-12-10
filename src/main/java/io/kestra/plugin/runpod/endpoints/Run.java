package io.kestra.plugin.runpod.endpoints;

import com.fasterxml.jackson.core.JsonProcessingException;
import io.kestra.core.exceptions.IllegalVariableEvaluationException;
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
import io.kestra.plugin.runpod.models.ServerlessJob;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.ToString;
import lombok.experimental.SuperBuilder;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.Callable;

@SuperBuilder
@ToString
@EqualsAndHashCode
@Getter
@NoArgsConstructor
@Schema(
    title = "Run a RunPod serverless job",
    description = """
        Submits a job to a queue-based endpoint through api.runpod.ai. Returns its ID immediately unless waitForCompletion is true. A failed wait attempts to cancel the remote job; an abrupt worker shutdown may prevent cancellation. Never retry an uncertain submission blindly because it may create a second billable job.
        """
)
@Plugin(
    examples = {
        @Example(
            title = "Run a serverless job and wait for its result",
            full = true,
            code = """
                id: runpod_run_endpoint
                namespace: company.team

                inputs:
                  - id: endpointId
                    type: STRING
                  - id: prompt
                    type: STRING

                tasks:
                  - id: run_job
                    type: io.kestra.plugin.runpod.endpoints.Run
                    apiKey: "{{ secret('RUNPOD_API_KEY') }}"
                    endpointId: "{{ inputs.endpointId }}"
                    input:
                      prompt: "{{ inputs.prompt }}"
                    waitForCompletion: true
                    waitTimeout: PT10M
                  - id: log_status
                    type: io.kestra.plugin.core.log.Log
                    message: "RunPod job {{ outputs.run_job.id }} finished with status {{ outputs.run_job.status }}"
                """
        )
    }
)
public class Run extends AbstractRunPodTask implements RunnableTask<ServerlessJob> {
    private static final String WORKLOAD_BASE_URL = "https://api.runpod.ai";
    private static final int INLINE_OUTPUT_LIMIT_BYTES = 1024 * 1024;

    @Schema(title = "Serverless API base URL", description = """
        HTTPS origin for RunPod serverless workload requests. Defaults to https://api.runpod.ai.
        """)
    @NotNull
    @Builder.Default
    @PluginProperty(group = "connection")
    private Property<String> workloadBaseUrl = Property.ofValue(WORKLOAD_BASE_URL);

    @Schema(title = "Endpoint ID", description = "ID of a queue-based RunPod serverless endpoint.")
    @NotNull
    @PluginProperty(group = "main")
    private Property<String> endpointId;

    @Schema(title = "Job input", description = """
        JSON object passed as the request's input field. Keep sensitive values out of logs and shared flow outputs.
        """)
    @NotNull
    @PluginProperty(group = "main")
    @ToString.Exclude
    private Property<Map<String, Object>> input;

    @Schema(title = "Wait for completion", description = """
        Whether to poll the job until a terminal state. Defaults to false; the job continues remotely after this task returns.
        """)
    @NotNull
    @Builder.Default
    @PluginProperty(group = "execution")
    private Property<Boolean> waitForCompletion = Property.ofValue(false);

    @Schema(title = "Wait timeout", description = """
        Maximum time to wait after submission. On timeout, the task attempts to cancel the remote job. Defaults to 10 minutes.
        """)
    @NotNull
    @Builder.Default
    @PluginProperty(group = "execution")
    private Property<Duration> waitTimeout = Property.ofValue(Duration.ofMinutes(10));

    @Schema(title = "Poll interval", description = """
        Time between successful status checks. Defaults to 5 seconds.
        """)
    @NotNull
    @Builder.Default
    @PluginProperty(group = "execution")
    private Property<Duration> pollInterval = Property.ofValue(Duration.ofSeconds(5));

    @Override
    public ServerlessJob run(RunContext runContext) throws Exception {
        String rEndpointId = requireRendered(runContext, endpointId, String.class, "Endpoint ID");
        String rEncodedEndpointId = ResourceId.encodePathSegment(rEndpointId, "Endpoint");
        if (input == null) {
            throw new IllegalArgumentException("Job input is required");
        }
        Map<String, Object> rInput = runContext.render(input).asMap(String.class, Object.class);
        boolean rWait = requireRendered(runContext, waitForCompletion, Boolean.class, "Wait for completion");
        Duration rTimeout = requireRendered(runContext, waitTimeout, Duration.class, "Wait timeout");
        Duration rPollInterval = requireRendered(runContext, pollInterval, Duration.class, "Poll interval");
        if (rTimeout.isNegative() || rTimeout.isZero() || rPollInterval.isNegative() || rPollInterval.isZero()) {
            throw new IllegalArgumentException("Wait timeout and poll interval must be positive");
        }
        long timeoutNanos = rTimeout.toNanos();
        long pollIntervalNanos = rPollInterval.toNanos();

        HttpRequest request = HttpRequest.builder()
            .method("POST")
            .uri(workloadUri(runContext, "/v2/" + rEncodedEndpointId + "/run"))
            .addHeader("Accept", "application/json")
            .body(nonRepeatableJsonBody(Map.of("input", rInput)))
            .build();

        try (HttpClient client = openClient(runContext, Duration.ofSeconds(30), true)) {
            HttpResponse<String> response;
            try {
                response = execute(client, request, String.class);
            } catch (HttpClientResponseException error) {
                throw submissionResponseError(error.getResponse());
            } catch (Exception error) {
                throw new IllegalStateException("RunPod job submission response was unavailable. The job may have been queued; do not submit it again blindly.", error);
            }
            if (response.getStatus().getCode() < 200 || response.getStatus().getCode() >= 300) {
                throw submissionResponseError(response);
            }
            ServerlessJob submitted = parseJob(response.getBody(), "submission");
            runContext.logger().info("Submitted RunPod serverless job {} to endpoint {}", submitted.getId(), rEndpointId);
            if (!rWait) {
                return storeLargeOutput(runContext, submitted);
            }

            registerCancellation(() -> {
                try {
                    cancelJob(runContext, rEncodedEndpointId, submitted.getId());
                    runContext.logger().info("Cancelled RunPod serverless job {} after cancellation", submitted.getId());
                    return null;
                } catch (Exception error) {
                    runContext.logger().error("Could not cancel RunPod serverless job {} after cancellation", submitted.getId(), error);
                    throw error;
                }
            });

            try {
                Duration idleTimeout = rTimeout.compareTo(Duration.ofSeconds(30)) < 0 ? rTimeout : Duration.ofSeconds(30);
                ServerlessJob completed;
                try (HttpClient pollingClient = openClient(runContext, idleTimeout, true)) {
                    completed = awaitWithinTimeout(runContext, pollingClient, rEncodedEndpointId, submitted,
                        timeoutNanos, pollIntervalNanos);
                }
                if ("COMPLETED".equals(completed.getStatus())) {
                    clearCancellation();
                    return storeLargeOutput(runContext, completed);
                }
                throw new IllegalStateException("RunPod serverless job " + submitted.getId() + " ended with status " + completed.getStatus());
            } catch (Exception waitFailure) {
                if (waitFailure instanceof JobTerminalException) {
                    clearCancellation();
                    throw waitFailure;
                }
                throw cancelAfterFailedWait(runContext, rEncodedEndpointId, submitted.getId(), waitFailure);
            }
        }
    }

    private ServerlessJob awaitWithinTimeout(RunContext runContext, HttpClient client, String encodedEndpointId,
                                             ServerlessJob submitted, long timeoutNanos, long pollIntervalNanos) throws Exception {
        return RunPodWait.withHardDeadline(timeoutNanos, "Timed out waiting for RunPod serverless job " + submitted.getId(),
            () -> awaitJob(runContext, client, encodedEndpointId, submitted, timeoutNanos, pollIntervalNanos));
    }

    private ServerlessJob awaitJob(RunContext runContext, HttpClient client, String encodedEndpointId,
                                   ServerlessJob submitted, long timeoutNanos, long pollIntervalNanos) throws Exception {
        long startedAt = System.nanoTime();
        ServerlessJob current = submitted;
        while (true) {
            if (isCancellationRequested()) {
                throw new InterruptedException("RunPod serverless job wait was cancelled");
            }
            switch (current.getStatus()) {
                case "COMPLETED" -> { return current; }
                case "FAILED", "CANCELLED", "TIMED_OUT" -> throw new JobTerminalException(
                    "RunPod serverless job " + submitted.getId() + " ended with status " + current.getStatus());
                case "IN_QUEUE", "IN_PROGRESS" -> { }
                default -> throw new IllegalStateException("RunPod serverless job " + submitted.getId() +
                    " has an unknown status: " + current.getStatus());
            }

            RunPodWait.pauseBeforeDeadline(Duration.ofNanos(pollIntervalNanos), startedAt, timeoutNanos,
                "Timed out waiting for RunPod serverless job " + submitted.getId());
            current = pollJob(runContext, client, encodedEndpointId, submitted.getId(), startedAt, timeoutNanos);
        }
    }

    private ServerlessJob pollJob(RunContext runContext, HttpClient client, String encodedEndpointId,
                                  String jobId, long startedAt, long timeoutNanos) throws Exception {
        HttpRequest request = HttpRequest.builder()
            .method("GET")
            .uri(workloadUri(runContext, "/v2/" + encodedEndpointId + "/status/" + ResourceId.encodePathSegment(jobId, "Job")))
            .addHeader("Accept", "application/json")
            .build();

        return RunPodWait.retryGet(() -> {
            HttpResponse<String> response = execute(client, request, String.class);
            int status = response.getStatus().getCode();
            if (status != 200) {
                throw new HttpClientResponseException("RunPod job " + jobId + " status check failed (" + status + ")", response);
            }
            ServerlessJob job = parseJob(response.getBody(), "status");
            if (!jobId.equals(job.getId())) {
                throw new IllegalStateException("RunPod returned a different job ID while polling " + jobId);
            }
            return job;
        }, startedAt, timeoutNanos, "Timed out waiting for RunPod serverless job " + jobId);
    }

    private IllegalStateException cancelAfterFailedWait(RunContext runContext, String encodedEndpointId,
                                                        String jobId, Exception waitFailure) {
        boolean interrupted = waitFailure instanceof InterruptedException || Thread.currentThread().isInterrupted();
        if (interrupted) {
            Thread.interrupted();
        }
        Exception cancelFailure = null;
        Callable<Void> cleanup = claimCancellation();
        try {
            if (cleanup != null) {
                cleanup.call();
            }
            runContext.logger().info("Cancelled RunPod serverless job {} after wait failed", jobId);
        } catch (Exception error) {
            cancelFailure = error;
            runContext.logger().error("Could not cancel RunPod serverless job {} after wait failed; check its status before resubmitting", jobId);
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
        IllegalStateException result = new IllegalStateException(
            "RunPod serverless job " + jobId + " did not complete while waiting. " +
                (cleanup == null ? "Job cancellation was already requested." :
                    cancelFailure == null ? "Job cancellation succeeded." : "Job cancellation failed; check the job before resubmitting."),
            waitFailure
        );
        if (cancelFailure != null) {
            result.addSuppressed(cancelFailure);
        }
        return result;
    }

    private void cancelJob(RunContext runContext, String encodedEndpointId, String jobId) throws Exception {
        HttpRequest request = HttpRequest.builder()
            .method("POST")
            .uri(workloadUri(runContext, "/v2/" + encodedEndpointId + "/cancel/" + ResourceId.encodePathSegment(jobId, "Job")))
            .addHeader("Accept", "application/json")
            .build();
        try (HttpClient client = openClient(runContext, Duration.ofSeconds(30), true)) {
            HttpResponse<String> response = execute(client, request, String.class);
            if (response.getStatus().getCode() < 200 || response.getStatus().getCode() >= 300) {
                throw new HttpClientResponseException("RunPod job cancellation failed (" + response.getStatus().getCode() + ")", response);
            }
            ServerlessJob cancelled = parseJob(response.getBody(), "cancellation");
            if (!jobId.equals(cancelled.getId()) || !"CANCELLED".equals(cancelled.getStatus())) {
                throw new IllegalStateException("RunPod did not confirm cancellation of job " + jobId);
            }
        }
    }

    private ServerlessJob parseJob(String body, String operation) {
        if (body == null || body.isBlank()) {
            throw new IllegalStateException("RunPod returned an empty job " + operation + " response. A submitted job may still be running.");
        }
        ServerlessJob result;
        try {
            result = JacksonMapper.ofJson(false).readValue(body, ServerlessJob.class);
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("RunPod returned a malformed job " + operation + " response. A submitted job may still be running.", error);
        }
        if (result == null || result.getId() == null || result.getId().isBlank() ||
            result.getStatus() == null || result.getStatus().isBlank()) {
            throw new IllegalStateException("RunPod job " + operation + " response is missing id or status. A submitted job may still be running.");
        }
        return result;
    }

    private ServerlessJob storeLargeOutput(RunContext runContext, ServerlessJob job) throws Exception {
        if (job.getOutput() == null) {
            return job;
        }
        byte[] json = JacksonMapper.ofJson().writeValueAsBytes(job.getOutput());
        if (json.length <= INLINE_OUTPUT_LIMIT_BYTES) {
            return job;
        }
        Path file = runContext.workingDir().createTempFile(".json").toFile().toPath();
        Files.write(file, json);
        URI uri = runContext.storage().putFile(file.toFile());
        runContext.logger().info("Stored large output for RunPod serverless job {} at {}", job.getId(), uri);
        return job.toBuilder().output(null).outputUri(uri).build();
    }

    private HttpClientResponseException submissionResponseError(HttpResponse<?> response) {
        if (response == null) {
            throw new IllegalStateException("RunPod job submission response was unavailable. The job may have been queued; do not submit it again blindly.");
        }
        int status = response.getStatus().getCode();
        String detail = switch (status) {
            case 400 -> "Check the endpoint ID and input JSON.";
            case 401 -> "Check the API key.";
            case 403 -> "Check API key permissions for the endpoint.";
            case 404 -> "Check the endpoint ID and confirm it is queue-based.";
            case 429 -> "The endpoint is rate-limited; retry after its rate limit clears.";
            default -> "The job may have been queued; do not submit it again blindly.";
        };
        return new HttpClientResponseException("RunPod job submission failed (" + status + "). " + detail, response);
    }

    private URI workloadUri(RunContext runContext, String path) throws IllegalVariableEvaluationException {
        return apiUri(runContext, workloadBaseUrl, WORKLOAD_BASE_URL, path);
    }

    private static class JobTerminalException extends IllegalStateException {
        private JobTerminalException(String message) {
            super(message);
        }
    }
}
