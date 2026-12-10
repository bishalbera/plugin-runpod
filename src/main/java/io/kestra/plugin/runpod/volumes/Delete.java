package io.kestra.plugin.runpod.volumes;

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
    title = "Delete a RunPod network volume",
    description = """
        Permanently deletes a network volume and its stored data. RunPod rejects deletion during the first five minutes after creation. The API key must have the volumes:write scope.
        """
)
@Plugin(
    examples = {
        @Example(
            title = "Delete a RunPod network volume",
            full = true,
            code = """
                id: runpod_delete_network_volume
                namespace: company.team

                inputs:
                  - id: volumeId
                    type: STRING

                tasks:
                  - id: delete_volume
                    type: io.kestra.plugin.runpod.volumes.Delete
                    apiKey: "{{ secret('RUNPOD_API_KEY') }}"
                    volumeId: "{{ inputs.volumeId }}"
                """
        )
    }
)
public class Delete extends AbstractRunPodTask implements RunnableTask<VoidOutput> {
    @Schema(title = "Network volume ID", description = """
        ID of the RunPod network volume to delete.
        """)
    @NotNull
    @PluginProperty(group = "main")
    private Property<String> volumeId;

    @Override
    public VoidOutput run(RunContext runContext) throws Exception {
        var rVolumeId = requireRendered(runContext, volumeId, String.class, "Network volume ID");
        var rEncodedVolumeId = ResourceId.encodePathSegment(rVolumeId, "Network volume");
        var request = HttpRequest.builder()
            .method("DELETE")
            .uri(controlPlaneUri(runContext, "/v2/network-volumes/" + rEncodedVolumeId))
            .addHeader("Accept", "application/json")
            .build();

        HttpResponse<String> response;
        try {
            response = execute(runContext, request, String.class);
        } catch (HttpClientResponseException error) {
            if (error.getResponse() != null) {
                var status = error.getResponse().getStatus().getCode();
                if (status == 404) {
                    throw new HttpClientResponseException("RunPod network volume not found (404). Check volumeId.", error.getResponse());
                }
                if (status == 409) {
                    throw new HttpClientResponseException(
                        "RunPod cannot delete a network volume within five minutes of creation (409). Retry after the time given in the API error detail.",
                        error.getResponse()
                    );
                }
            }
            throw error;
        }
        if (response.getStatus().getCode() != 204) {
            throw new IllegalStateException("Unexpected RunPod network volume delete response status: " + response.getStatus().getCode());
        }

        runContext.logger().info("Deleted RunPod network volume {}", rVolumeId);
        return null;
    }
}
