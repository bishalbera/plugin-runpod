package io.kestra.plugin.runpod.endpoints;

import com.fasterxml.jackson.core.JsonProcessingException;
import io.kestra.core.exceptions.IllegalVariableEvaluationException;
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
import io.kestra.plugin.runpod.ResourceId;
import io.kestra.plugin.runpod.models.ServerlessJob;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.ToString;
import lombok.experimental.SuperBuilder;

import java.io.IOException;
import java.net.URI;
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
    title = "Run a RunPod serverless job",
    description = "Submits a job to a queue-based endpoint through api.runpod.ai. Returns its ID immediately unless waitForCompletion is true. A failed wait attempts to cancel the remote job; an abrupt worker shutdown may prevent cancellation. Never retry an uncertain submission blindly because it may create a second billable job."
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
    private static final int MAX_POLL_ATTEMPTS = 5;

    @Schema(title = "Endpoint ID", description = "ID of a queue-based RunPod serverless endpoint.")
    @NotNull
    @PluginProperty(group = "main")
    private Property<String> endpointId;

    @Schema(title = "Job input", description = "JSON object passed as the request's input field. Keep sensitive values out of logs and shared flow outputs.")
    @NotNull
    @PluginProperty(group = "main")
    @ToString.Exclude
    private Property<Map<String, Object>> input;

    @Schema(title = "Wait for completion", description = "Whether to poll the job until a terminal state. Defaults to false; the job continues remotely after this task returns.")
    @NotNull
    @Builder.Default
    @PluginProperty(group = "processing")
    private Property<Boolean> waitForCompletion = Property.ofValue(false);

    @Schema(title = "Wait timeout", description = "Maximum time to wait after submission. On timeout, the task attempts to cancel the remote job. Defaults to 10 minutes.")
    @NotNull
    @Builder.Default
    @PluginProperty(group = "processing")
    private Property<Duration> waitTimeout = Property.ofValue(Duration.ofMinutes(10));

    @Schema(title = "Poll interval", description = "Time between successful status checks. Defaults to 5 seconds.")
    @NotNull
    @Builder.Default
    @PluginProperty(group = "processing")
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
                return submitted;
            }

            try {
                Duration idleTimeout = rTimeout.compareTo(Duration.ofSeconds(30)) < 0 ? rTimeout : Duration.ofSeconds(30);
                ServerlessJob completed;
                try (HttpClient pollingClient = openClient(runContext, idleTimeout, true)) {
                    completed = awaitWithinTimeout(runContext, pollingClient, rEncodedEndpointId, submitted,
                        timeoutNanos, pollIntervalNanos);
                }
                if ("COMPLETED".equals(completed.getStatus())) {
                    return completed;
                }
                throw new IllegalStateException("RunPod serverless job " + submitted.getId() + " ended with status " + completed.getStatus());
            } catch (Exception waitFailure) {
                if (waitFailure instanceof JobTerminalException) {
                    throw waitFailure;
                }
                throw cancelAfterFailedWait(runContext, rEncodedEndpointId, submitted.getId(), waitFailure);
            }
        }
    }

    private ServerlessJob awaitWithinTimeout(RunContext runContext, HttpClient client, String encodedEndpointId,
                                             ServerlessJob submitted, long timeoutNanos, long pollIntervalNanos) throws Exception {
        // A hard deadline also bounds core HTTP client waits on Retry-After.
        ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
        Future<ServerlessJob> waiting = executor.submit(() -> awaitJob(runContext, client, encodedEndpointId,
            submitted, timeoutNanos, pollIntervalNanos));
        try {
            return waiting.get(timeoutNanos, TimeUnit.NANOSECONDS);
        } catch (TimeoutException error) {
            throw new IllegalStateException("Timed out waiting for RunPod serverless job " + submitted.getId(), error);
        } catch (ExecutionException error) {
            if (error.getCause() instanceof Exception cause) {
                throw cause;
            }
            if (error.getCause() instanceof Error cause) {
                throw cause;
            }
            throw new IllegalStateException("RunPod serverless job wait failed", error.getCause());
        } finally {
            waiting.cancel(true);
            executor.shutdownNow();
        }
    }

    private ServerlessJob awaitJob(RunContext runContext, HttpClient client, String encodedEndpointId,
                                   ServerlessJob submitted, long timeoutNanos, long pollIntervalNanos) throws Exception {
        long startedAt = nanoTime();
        ServerlessJob current = submitted;
        while (true) {
            switch (current.getStatus()) {
                case "COMPLETED" -> { return current; }
                case "FAILED", "CANCELLED", "TIMED_OUT" -> throw new JobTerminalException(
                    "RunPod serverless job " + submitted.getId() + " ended with status " + current.getStatus());
                case "IN_QUEUE", "IN_PROGRESS" -> { }
                default -> throw new IllegalStateException("RunPod serverless job " + submitted.getId() +
                    " has an unknown status: " + current.getStatus());
            }

            pauseBeforeDeadline(Duration.ofNanos(pollIntervalNanos), startedAt, timeoutNanos, submitted.getId());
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

        for (int attempt = 1; attempt <= MAX_POLL_ATTEMPTS; attempt++) {
            if (Thread.currentThread().isInterrupted()) {
                throw new InterruptedException("RunPod serverless job wait was interrupted");
            }
            Duration retryAfter = null;
            try {
                HttpResponse<String> response = execute(client, request, String.class);
                int status = response.getStatus().getCode();
                if (status == 200) {
                    ServerlessJob job = parseJob(response.getBody(), "status");
                    if (!jobId.equals(job.getId())) {
                        throw new IllegalStateException("RunPod returned a different job ID while polling " + jobId);
                    }
                    return job;
                }
                if (status != 429 && status < 500) {
                    throw new HttpClientResponseException("RunPod job " + jobId + " status check failed (" + status + ")", response);
                }
                retryAfter = status == 429 ? retryAfter(response) : null;
                if (attempt == MAX_POLL_ATTEMPTS) {
                    throw new HttpClientResponseException("RunPod job " + jobId + " status check exhausted retries (" + status + ")", response);
                }
            } catch (HttpClientRequestException error) {
                if (attempt == MAX_POLL_ATTEMPTS) {
                    throw error;
                }
            } catch (RuntimeException error) {
                if (!(error.getCause() instanceof IOException) || attempt == MAX_POLL_ATTEMPTS) {
                    throw error;
                }
            }
            Duration delay = retryAfter == null ? Duration.ofSeconds(1L << (attempt - 1)) : retryAfter;
            pauseBeforeDeadline(delay.plus(retryJitter()), startedAt, timeoutNanos, jobId);
        }
        throw new IllegalStateException("RunPod job " + jobId + " polling exhausted its retry attempts");
    }

    private IllegalStateException cancelAfterFailedWait(RunContext runContext, String encodedEndpointId,
                                                        String jobId, Exception waitFailure) {
        boolean interrupted = waitFailure instanceof InterruptedException || Thread.currentThread().isInterrupted();
        if (interrupted) {
            Thread.interrupted();
        }
        Exception cancelFailure = null;
        try {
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
                (cancelFailure == null ? "Job cancellation succeeded." : "Job cancellation failed; check the job before resubmitting."),
            waitFailure
        );
        if (cancelFailure != null) {
            result.addSuppressed(cancelFailure);
        }
        return result;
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

    private Duration retryAfter(HttpResponse<?> response) {
        if (response.getHeaders() == null) {
            return null;
        }
        String value = response.getHeaders().firstValue("Retry-After").orElse(null);
        if (value == null) {
            return null;
        }
        try {
            long seconds = Long.parseLong(value.trim());
            return seconds >= 0 ? Duration.ofSeconds(Math.min(seconds, 600L)) : null;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private void pauseBeforeDeadline(Duration delay, long startedAt, long timeoutNanos, String jobId) throws InterruptedException {
        long remainingNanos = timeoutNanos - (nanoTime() - startedAt);
        if (remainingNanos <= 0) {
            throw new IllegalStateException("Timed out waiting for RunPod serverless job " + jobId);
        }
        pause(Duration.ofNanos(Math.min(delay.toNanos(), remainingNanos)));
        if (nanoTime() - startedAt >= timeoutNanos) {
            throw new IllegalStateException("Timed out waiting for RunPod serverless job " + jobId);
        }
    }

    protected URI workloadUri(RunContext runContext, String path) throws IllegalVariableEvaluationException {
        return apiUri(runContext, Property.ofValue(WORKLOAD_BASE_URL), WORKLOAD_BASE_URL, path);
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

    private static class JobTerminalException extends IllegalStateException {
        private JobTerminalException(String message) {
            super(message);
        }
    }
}
