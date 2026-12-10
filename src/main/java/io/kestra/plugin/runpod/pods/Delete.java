package io.kestra.plugin.runpod.pods;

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
    title = "Delete a RunPod Pod",
    description = """
        Permanently terminates a Pod and releases its compute. Host-local persistent storage is destroyed; network volumes are detached, not deleted. The API key must have the pods:write scope.
        """
)
@Plugin(
    examples = {
        @Example(
            title = "Delete a RunPod Pod",
            full = true,
            code = """
                id: runpod_delete_pod
                namespace: company.team

                inputs:
                  - id: podId
                    type: STRING

                tasks:
                  - id: delete_pod
                    type: io.kestra.plugin.runpod.pods.Delete
                    apiKey: "{{ secret('RUNPOD_API_KEY') }}"
                    podId: "{{ inputs.podId }}"
                """
        )
    }
)
public class Delete extends AbstractRunPodTask implements RunnableTask<VoidOutput> {

    @Schema(title = "Pod ID", description = """
        ID of the RunPod Pod to terminate.
        """)
    @NotNull
    @PluginProperty(group = "main")
    private Property<String> podId;

    @Override
    public VoidOutput run(RunContext runContext) throws Exception {
        var rPodId = requireRendered(runContext, podId, String.class, "Pod ID");
        var rEncodedPodId = ResourceId.encodePathSegment(rPodId, "Pod");
        var request = HttpRequest.builder()
            .method("DELETE")
            .uri(controlPlaneUri(runContext, "/v2/pods/" + rEncodedPodId))
            .addHeader("Accept", "application/json")
            .build();

        HttpResponse<String> response;
        try {
            response = execute(runContext, request, String.class);
        } catch (HttpClientResponseException error) {
            if (error.getResponse() != null) {
                var status = error.getResponse().getStatus().getCode();
                if (status == 404) {
                    throw new HttpClientResponseException("RunPod Pod not found (404). Check podId.", error.getResponse());
                }
                if (status == 409) {
                    throw new HttpClientResponseException("RunPod Pod belongs to a cluster (409). Delete the cluster instead.", error.getResponse());
                }
            }
            throw error;
        }
        if (response.getStatus().getCode() != 204) {
            throw new IllegalStateException("Unexpected RunPod Pod delete response status: " + response.getStatus().getCode());
        }

        runContext.logger().info("Terminated RunPod Pod {}", rPodId);
        return null;
    }
}
