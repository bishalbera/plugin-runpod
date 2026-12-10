package io.kestra.plugin.runpod.endpoints;

import io.kestra.core.http.HttpRequest;
import io.kestra.core.http.HttpResponse;
import io.kestra.core.http.client.HttpClientResponseException;
import io.kestra.core.models.annotations.Example;
import io.kestra.core.models.annotations.Plugin;
import io.kestra.core.models.annotations.PluginProperty;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.RunnableTask;
import io.kestra.core.models.tasks.VoidOutput;
import io.kestra.core.runners.RunContext;
import io.kestra.plugin.runpod.AbstractRunPodTask;
import io.kestra.plugin.runpod.ResourceId;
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
    title = "Delete a RunPod serverless endpoint",
    description = """
        Permanently deletes an endpoint and its bound template. RunPod terminates its workers and cancels queued and active jobs. The API key must have the serverless:write scope.
        """
)
@Plugin(
    examples = {
        @Example(
            title = "Delete a RunPod serverless endpoint",
            full = true,
            code = """
                id: runpod_delete_endpoint
                namespace: company.team

                inputs:
                  - id: endpointId
                    type: STRING

                tasks:
                  - id: delete_endpoint
                    type: io.kestra.plugin.runpod.endpoints.Delete
                    apiKey: "{{ secret('RUNPOD_API_KEY') }}"
                    endpointId: "{{ inputs.endpointId }}"
                """
        )
    }
)
public class Delete extends AbstractRunPodTask implements RunnableTask<VoidOutput> {
    @Schema(title = "Endpoint ID", description = """
        ID of the RunPod serverless endpoint to delete.
        """)
    @NotNull
    @PluginProperty(group = "main")
    private Property<String> endpointId;

    @Override
    public VoidOutput run(RunContext runContext) throws Exception {
        var rEndpointId = requireRendered(runContext, endpointId, String.class, "Endpoint ID");
        var rEncodedEndpointId = ResourceId.encodePathSegment(rEndpointId, "Endpoint");
        var request = HttpRequest.builder()
            .method("DELETE")
            .uri(controlPlaneUri(runContext, "/v2/serverless/" + rEncodedEndpointId))
            .addHeader("Accept", "application/json")
            .build();

        HttpResponse<String> response;
        try {
            response = execute(runContext, request, String.class);
        } catch (HttpClientResponseException error) {
            if (error.getResponse() != null && error.getResponse().getStatus().getCode() == 404) {
                throw new HttpClientResponseException("RunPod serverless endpoint not found (404). Check endpointId.", error.getResponse());
            }
            throw error;
        }
        if (response.getStatus().getCode() != 204) {
            throw new IllegalStateException("Unexpected RunPod serverless endpoint delete response status: " + response.getStatus().getCode());
        }

        runContext.logger().info("Deleted RunPod serverless endpoint {}", rEndpointId);
        return null;
    }
}
