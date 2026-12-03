package io.kestra.plugin.runpod.pods;

import io.kestra.core.http.HttpRequest;
import io.kestra.core.http.HttpResponse;
import io.kestra.core.http.client.HttpClientResponseException;
import io.kestra.core.models.annotations.Example;
import io.kestra.core.models.annotations.Plugin;
import io.kestra.core.models.annotations.PluginProperty;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.RunnableTask;
import io.kestra.core.runners.RunContext;
import io.kestra.plugin.runpod.AbstractRunPodTask;
import io.kestra.plugin.runpod.models.Pod;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.ToString;
import lombok.experimental.SuperBuilder;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

@SuperBuilder
@ToString
@EqualsAndHashCode
@Getter
@NoArgsConstructor
@Schema(
    title = "Get a RunPod Pod",
    description = "Retrieves a Pod by ID from the RunPod API v2. The API key must have the pods:read scope."
)
@Plugin(
    examples = {
        @Example(
            title = "Get a Pod and log its status",
            full = true,
            code = """
                id: runpod_get_pod
                namespace: company.team

                inputs:
                  - id: podId
                    type: STRING

                tasks:
                  - id: get_pod
                    type: io.kestra.plugin.runpod.pods.Get
                    apiKey: "{{ secret('RUNPOD_API_KEY') }}"
                    podId: "{{ inputs.podId }}"
                  - id: log_status
                    type: io.kestra.plugin.core.log.Log
                    message: "Pod {{ outputs.get_pod.id }} is {{ outputs.get_pod.status }}"
                """
        )
    }
)
public class Get extends AbstractRunPodTask implements RunnableTask<Pod> {

    @Schema(
        title = "Pod ID",
        description = "ID of the RunPod Pod to retrieve."
    )
    @NotNull
    @PluginProperty(group = "main")
    private Property<String> podId;

    @Override
    public Pod run(RunContext runContext) throws Exception {
        String renderedPodId = requireRendered(runContext, podId, String.class, "Pod ID");

        if (renderedPodId.isBlank()) {
            throw new IllegalArgumentException("Pod ID must not be blank");
        }
        if (renderedPodId.equals(".") || renderedPodId.equals("..")) {
            throw new IllegalArgumentException("Pod ID must be a single path segment");
        }

        String encodedPodId = URLEncoder.encode(renderedPodId, StandardCharsets.UTF_8).replace("+", "%20");
        HttpRequest request = HttpRequest.builder()
            .method("GET")
            .uri(controlPlaneUri(runContext, "/v2/pods/" + encodedPodId))
            .addHeader("Accept", "application/json")
            .build();

        HttpResponse<Pod> response;
        try {
            response = execute(runContext, request, Pod.class);
        } catch (HttpClientResponseException error) {
            if (error.getResponse() != null && error.getResponse().getStatus().getCode() == 404) {
                throw new HttpClientResponseException("RunPod Pod not found (404). Check podId.", error.getResponse());
            }
            throw error;
        }
        if (response.getStatus().getCode() != 200) {
            throw new IllegalStateException("Unexpected RunPod Pod response status: " + response.getStatus().getCode());
        }

        Pod result = response.getBody();
        if (result == null) {
            throw new IllegalStateException("RunPod returned an empty Pod response");
        }
        if (result.getId() == null || result.getId().isBlank()) {
            throw new IllegalStateException("RunPod Pod response is missing id");
        }

        return result;
    }
}
