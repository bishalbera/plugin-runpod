package io.kestra.plugin.runpod;

import com.fasterxml.jackson.core.JsonProcessingException;
import io.kestra.core.exceptions.IllegalVariableEvaluationException;
import io.kestra.core.http.HttpRequest;
import io.kestra.core.http.HttpResponse;
import io.kestra.core.http.client.HttpClient;
import io.kestra.core.http.client.HttpClientResponseException;
import io.kestra.core.http.client.configurations.BearerAuthConfiguration;
import io.kestra.core.http.client.configurations.HttpConfiguration;
import io.kestra.core.http.client.configurations.TimeoutConfiguration;
import io.kestra.core.models.annotations.PluginProperty;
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

@SuperBuilder
@ToString
@EqualsAndHashCode
@Getter
@NoArgsConstructor
public abstract class AbstractRunPodTask extends Task {

    private static final String BASE_URL = "https://api.runpod.io";

    @Schema(
        title = "RunPod api key",
        description = "RunPod API key used to authenticate requests. Provide it through a Kestra secret."
    )
    @NotNull
    @PluginProperty(secret = true, group = "connection")
    @ToString.Exclude
    private Property<String> apiKey;

    @Schema(
        title = "RunPod API base URL",
        description = "Base URL for RunPod resource management requests. Defaults to https://api.runpod.io."
    )
    @NotNull
    @Builder.Default
    @PluginProperty(group = "connection")
    private Property<String> apiBaseUrl = Property.ofValue(BASE_URL);

    protected static <T> T requireRendered(RunContext runContext, Property<T> property, Class<T> type, String propertyName) throws IllegalVariableEvaluationException {
        return runContext.render(property).as(type).orElseThrow(
            () -> new IllegalArgumentException(propertyName + " is required")
        );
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
        return apiUri(runContext, apiBaseUrl, BASE_URL, path);
    }

    protected final URI apiUri(RunContext runContext, Property<String> baseUrl, String defaultBaseUrl, String path) throws IllegalVariableEvaluationException {
        String renderedBaseUrl = runContext.render(baseUrl).as(String.class).orElse(defaultBaseUrl);
        if (renderedBaseUrl.isBlank()) {
            throw new IllegalArgumentException("RunPod API base URL must not be blank");
        }

        URI baseUri = URI.create(renderedBaseUrl);
        String host = baseUri.getHost();
        if (!"https".equalsIgnoreCase(baseUri.getScheme()) || host == null ||
            baseUri.getUserInfo() != null || baseUri.getRawQuery() != null || baseUri.getRawFragment() != null ||
            (baseUri.getRawPath() != null && !baseUri.getRawPath().isEmpty() && !"/".equals(baseUri.getRawPath()))) {
            throw new IllegalArgumentException("RunPod API base URL must be an HTTPS origin");
        }
        if (!path.startsWith("/") || path.startsWith("//") || path.contains("#")) {
            throw new IllegalArgumentException("RunPod API path must be relative to the configured origin");
        }

        String origin = renderedBaseUrl.endsWith("/") ? renderedBaseUrl.substring(0, renderedBaseUrl.length() - 1) : renderedBaseUrl;
        return URI.create(origin + path);
    }

    protected final <T> HttpResponse<T> execute(RunContext runContext, HttpRequest request, Class<T> responseType) throws Exception {
        try (HttpClient client = openClient(runContext)) {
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
        String renderedApiKey = requireRendered(runContext, apiKey, String.class, "RunPod API key");
        if (renderedApiKey.isBlank()) {
            throw new IllegalArgumentException("RunPod API key must not be blank");
        }

        HttpConfiguration.HttpConfigurationBuilder configuration = HttpConfiguration.builder()
            .auth(BearerAuthConfiguration.builder().token(Property.ofValue(renderedApiKey)).build())
            .followRedirects(Property.ofValue(false))
            .allowFailed(Property.ofValue(allowFailed));
        if (requestIdleTimeout != null) {
            configuration.timeout(TimeoutConfiguration.builder()
                .connectTimeout(Property.ofValue(requestIdleTimeout))
                .readIdleTimeout(Property.ofValue(requestIdleTimeout))
                .build());
        }

        return newHttpClient(runContext, configuration.build());
    }

    protected final <T> HttpResponse<T> execute(HttpClient client, HttpRequest request, Class<T> responseType) throws Exception {
        try {
            return client.request(request, responseType);
        } catch (HttpClientResponseException error) {
            HttpResponse<?> failedResponse = error.getResponse();
            if (failedResponse == null) {
                throw error;
            }
            String message = switch (failedResponse.getStatus().getCode()) {
                case 401 -> "RunPod rejected the request (401). Check the API key.";
                case 403 -> "RunPod rejected the request (403). Check the API key's required scope.";
                case 429 -> {
                    String retryAfter = failedResponse.getHeaders() == null ? null :
                        failedResponse.getHeaders().firstValue("retry-after").orElse(null);
                    yield "RunPod rate limit exceeded (429)." +
                        (retryAfter == null ? " Check Retry-After before retrying." : " Retry after " + retryAfter + " second(s).");
                }
                default -> null;
            };
            if (message == null) {
                throw error;
            }
            throw new HttpClientResponseException(message, failedResponse);
        } catch (RuntimeException error) {
            if (error.getCause() instanceof JsonProcessingException) {
                throw new IllegalStateException("RunPod returned an empty or malformed JSON response");
            }
            throw error;
        }
    }

    protected HttpClient newHttpClient(RunContext runContext, HttpConfiguration configuration) throws IllegalVariableEvaluationException {
        return new HttpClient(runContext, configuration);
    }
}
