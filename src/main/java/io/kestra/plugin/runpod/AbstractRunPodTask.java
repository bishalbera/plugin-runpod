package io.kestra.plugin.runpod;

import com.fasterxml.jackson.core.JsonProcessingException;
import io.kestra.core.exceptions.IllegalVariableEvaluationException;
import io.kestra.core.http.HttpRequest;
import io.kestra.core.http.HttpResponse;
import io.kestra.core.http.client.HttpClient;
import io.kestra.core.models.annotations.PluginProperty;
import io.kestra.core.models.WorkerJobLifecycle;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.Task;
import io.kestra.core.runners.RunContext;
import io.kestra.core.serializers.JacksonMapper;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.ToString;
import lombok.experimental.SuperBuilder;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

@SuperBuilder
@ToString
@EqualsAndHashCode
@Getter
@NoArgsConstructor
public abstract class AbstractRunPodTask extends Task implements WorkerJobLifecycle {
    @EqualsAndHashCode.Exclude
    @ToString.Exclude
    private final transient AtomicReference<Callable<Void>> cancellation = new AtomicReference<>();

    @EqualsAndHashCode.Exclude
    @ToString.Exclude
    private final transient AtomicBoolean cancellationRequested = new AtomicBoolean();

    @Schema(
        title = "RunPod api key",
        description = """
        RunPod API key used to authenticate requests. Provide it through a Kestra secret.
        """
    )
    @NotNull
    @PluginProperty(secret = true, group = "connection")
    @ToString.Exclude
    private Property<String> apiKey;

    @Schema(
        title = "RunPod API base URL",
        description = """
        Base URL for RunPod resource management requests. Defaults to https://api.runpod.io.
        """
    )
    @NotNull
    @Builder.Default
    @PluginProperty(group = "connection")
    private Property<String> apiBaseUrl = Property.ofValue(RunPodHttp.CONTROL_PLANE_BASE_URL);

    protected static <T> T requireRendered(RunContext runContext, Property<T> property, Class<T> type, String propertyName) throws IllegalVariableEvaluationException {
        return RunPodHttp.requireRendered(runContext, property, type, propertyName);
    }

    protected static HttpRequest.RequestBody nonRepeatableJsonBody(Object payload) throws JsonProcessingException {
        // A one-shot entity prevents the core HTTP client from replaying a resource-creating POST on 503.
        return HttpRequest.InputStreamRequestBody.builder()
            .content(new ByteArrayInputStream(JacksonMapper.ofJson().writeValueAsBytes(payload)))
            .contentType("application/json")
            .charset(StandardCharsets.UTF_8)
            .build();
    }

    protected final URI controlPlaneUri(RunContext runContext, String path) throws IllegalVariableEvaluationException {
        return apiUri(runContext, apiBaseUrl, RunPodHttp.CONTROL_PLANE_BASE_URL, path);
    }

    protected final URI apiUri(RunContext runContext, Property<String> baseUrl, String defaultBaseUrl, String path) throws IllegalVariableEvaluationException {
        return RunPodHttp.uri(runContext, baseUrl, defaultBaseUrl, path);
    }

    protected final <T> HttpResponse<T> execute(RunContext runContext, HttpRequest request, Class<T> responseType) throws Exception {
        try (var client = openClient(runContext)) {
            return execute(client, request, responseType);
        }
    }

    protected final HttpClient openClient(RunContext runContext) throws Exception {
        return openClient(runContext, null);
    }

    protected final HttpClient openClient(RunContext runContext, Duration requestIdleTimeout) throws Exception {
        return openClient(runContext, requestIdleTimeout, false);
    }

    protected final HttpClient openClient(RunContext runContext, Duration requestIdleTimeout, boolean allowFailed) throws Exception {
        return new HttpClient(runContext, RunPodHttp.configuration(runContext, apiKey, requestIdleTimeout, allowFailed));
    }

    protected final <T> HttpResponse<T> execute(HttpClient client, HttpRequest request, Class<T> responseType) throws Exception {
        return RunPodHttp.execute(client, request, responseType);
    }

    /** Register a remote cleanup only after the resource identifier is known. */
    protected final void registerCancellation(Callable<Void> cleanup) {
        cancellation.set(cleanup);
        if (cancellationRequested.get()) {
            dispatchCancellation();
        }
    }

    protected final Callable<Void> claimCancellation() {
        return cancellation.getAndSet(null);
    }

    protected final void clearCancellation() {
        cancellation.set(null);
    }

    protected final boolean isCancellationRequested() {
        return cancellationRequested.get();
    }

    /** Claim cleanup once, even if kill races with a failed wait, and preserve interruption. */
    protected final IllegalStateException failedWait(String resourceLabel, String resourceId,
                                                     String waitDescription, String cleanupAction,
                                                     Exception waitFailure) {
        var interrupted = waitFailure instanceof InterruptedException || Thread.currentThread().isInterrupted();
        if (interrupted) {
            Thread.interrupted();
        }
        Exception cleanupFailure = null;
        var cleanup = claimCancellation();
        try {
            if (cleanup != null) {
                cleanup.call();
            }
        } catch (Exception error) {
            cleanupFailure = error;
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }

        var outcome = cleanup == null ? cleanupAction + " was already requested" :
            cleanupFailure == null ? cleanupAction + " succeeded" : cleanupAction + " failed; check the remote resource before retrying";
        var result = new IllegalStateException(
            "RunPod " + resourceLabel + " " + resourceId + " " + waitDescription + ". " + outcome + ".", waitFailure);
        if (cleanupFailure != null) {
            result.addSuppressed(cleanupFailure);
        }
        return result;
    }

    @Override
    public void kill() {
        cancellationRequested.set(true);
        dispatchCancellation();
    }

    @Override
    public void stop() {
        kill();
    }

    private void dispatchCancellation() {
        var cleanup = claimCancellation();
        if (cleanup != null) {
            Thread.ofVirtual().start(() -> {
                try {
                    cleanup.call();
                } catch (Exception ignored) {
                    // The callback logs the resource ID and failure for operator recovery.
                }
            });
        }
    }
}
