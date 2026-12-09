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
import io.kestra.core.models.property.Property;
import io.kestra.core.runners.RunContext;

import java.net.URI;
import java.time.Duration;

/** Shared RunPod HTTP setup for tasks and polling triggers. */
public final class RunPodHttp {
    public static final String CONTROL_PLANE_BASE_URL = "https://api.runpod.io";

    private RunPodHttp() {
    }

    public static <T> T requireRendered(RunContext runContext, Property<T> property, Class<T> type, String propertyName)
        throws IllegalVariableEvaluationException {
        return runContext.render(property).as(type).orElseThrow(
            () -> new IllegalArgumentException(propertyName + " is required")
        );
    }

    public static URI uri(RunContext runContext, Property<String> baseUrl, String defaultBaseUrl, String path)
        throws IllegalVariableEvaluationException {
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

    public static HttpConfiguration configuration(RunContext runContext, Property<String> apiKey,
                                                   Duration requestIdleTimeout, boolean allowFailed)
        throws IllegalVariableEvaluationException {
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
        return configuration.build();
    }

    public static <T> HttpResponse<T> execute(HttpClient client, HttpRequest request, Class<T> responseType) throws Exception {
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
}
