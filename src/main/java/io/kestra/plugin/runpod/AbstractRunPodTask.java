package io.kestra.plugin.runpod;

import io.kestra.core.exceptions.IllegalVariableEvaluationException;
import io.kestra.core.http.HttpRequest;
import io.kestra.core.http.HttpResponse;
import io.kestra.core.http.client.HttpClient;
import io.kestra.core.http.client.configurations.BearerAuthConfiguration;
import io.kestra.core.http.client.configurations.HttpConfiguration;
import io.kestra.core.models.annotations.PluginProperty;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.Task;
import io.kestra.core.runners.RunContext;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.ToString;
import lombok.experimental.SuperBuilder;

import java.net.URI;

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

    protected final URI controlPlaneUri(RunContext runContext, String path) throws IllegalVariableEvaluationException {
        String renderedBaseUrl = requireRendered(runContext, apiBaseUrl, String.class, "RunPod API base URL");
        if (renderedBaseUrl.isBlank()) {
            throw new IllegalArgumentException("RunPod API base URL must not be blank");
        }

        URI baseUri = URI.create(renderedBaseUrl);
        String host = baseUri.getHost();
        boolean localHttp = "http".equalsIgnoreCase(baseUri.getScheme()) &&
            ("localhost".equalsIgnoreCase(host) || "127.0.0.1".equals(host) || "[::1]".equals(host) || "::1".equals(host));
        if ((!"https".equalsIgnoreCase(baseUri.getScheme()) && !localHttp) || host == null ||
            baseUri.getUserInfo() != null || baseUri.getRawQuery() != null || baseUri.getRawFragment() != null ||
            (baseUri.getRawPath() != null && !baseUri.getRawPath().isEmpty() && !"/".equals(baseUri.getRawPath()))) {
            throw new IllegalArgumentException("RunPod API base URL must be an HTTPS origin or a local HTTP origin");
        }
        if (!path.startsWith("/") || path.startsWith("//") || path.contains("#")) {
            throw new IllegalArgumentException("RunPod API path must be relative to the configured origin");
        }

        String origin = renderedBaseUrl.endsWith("/") ? renderedBaseUrl.substring(0, renderedBaseUrl.length() - 1) : renderedBaseUrl;
        return URI.create(origin + path);
    }

    protected final <T> HttpResponse<T> execute(RunContext runContext, HttpRequest request, Class<T> responseType) throws Exception {
        String renderedApiKey = requireRendered(runContext, apiKey, String.class, "RunPod API key");
        if (renderedApiKey.isBlank()) {
            throw new IllegalArgumentException("RunPod API key must not be blank");
        }

        HttpConfiguration configuration = HttpConfiguration.builder()
            .auth(BearerAuthConfiguration.builder().token(Property.ofValue(renderedApiKey)).build())
            .followRedirects(Property.ofValue(false))
            .build();

        try (HttpClient client = new HttpClient(runContext, configuration)) {
            return client.request(request, responseType);
        }
    }
}
