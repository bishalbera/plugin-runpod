package io.kestra.plugin.runpod.endpoints;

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
import io.kestra.plugin.runpod.ResourceId;
import io.kestra.plugin.runpod.models.Endpoint;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.ToString;
import lombok.experimental.SuperBuilder;

@SuperBuilder
@ToString
@EqualsAndHashCode
@Getter
@NoArgsConstructor
@Schema(
    title = "Get a RunPod serverless endpoint",
    description = """
        Retrieves an endpoint by ID from the RunPod resource management API. The API key must have the serverless:read scope.
        """
)
@Plugin(
    examples = {
        @Example(
            title = "Get a serverless endpoint and log its type",
            full = true,
            code = """
                id: runpod_get_endpoint
                namespace: company.team

                inputs:
                  - id: endpointId
                    type: STRING

                tasks:
                  - id: get_endpoint
                    type: io.kestra.plugin.runpod.endpoints.Get
                    apiKey: "{{ secret('RUNPOD_API_KEY') }}"
                    endpointId: "{{ inputs.endpointId }}"
                  - id: log_type
                    type: io.kestra.plugin.core.log.Log
                    message: "Endpoint {{ outputs.get_endpoint.id }} is {{ outputs.get_endpoint.type }}"
                """
        )
    }
)
public class Get extends AbstractRunPodTask implements RunnableTask<Endpoint> {
    @Schema(title = "Endpoint ID", description = """
        ID of the RunPod serverless endpoint to retrieve.
        """)
    @NotNull
    @PluginProperty(group = "main")
    private Property<String> endpointId;

    @Override
    public Endpoint run(RunContext runContext) throws Exception {
        var rEndpointId = requireRendered(runContext, endpointId, String.class, "Endpoint ID");
        var rEncodedEndpointId = ResourceId.encodePathSegment(rEndpointId, "Endpoint");
        var request = HttpRequest.builder()
            .method("GET")
            .uri(controlPlaneUri(runContext, "/v2/serverless/" + rEncodedEndpointId))
            .addHeader("Accept", "application/json")
            .build();

        HttpResponse<Endpoint> response;
        try {
            response = execute(runContext, request, Endpoint.class);
        } catch (HttpClientResponseException error) {
            if (error.getResponse() != null && error.getResponse().getStatus().getCode() == 404) {
                throw new HttpClientResponseException("RunPod serverless endpoint not found (404). Check endpointId.", error.getResponse());
            }
            throw error;
        }
        if (response.getStatus().getCode() != 200) {
            throw new IllegalStateException("Unexpected RunPod serverless endpoint response status: " + response.getStatus().getCode());
        }

        var result = response.getBody();
        if (result == null) {
            throw new IllegalStateException("RunPod returned an empty serverless endpoint response");
        }
        if (result.getId() == null || result.getId().isBlank()) {
            throw new IllegalStateException("RunPod serverless endpoint response is missing id");
        }

        return result;
    }
}
