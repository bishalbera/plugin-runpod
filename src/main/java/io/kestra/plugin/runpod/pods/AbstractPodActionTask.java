package io.kestra.plugin.runpod.pods;

import io.kestra.core.http.HttpRequest;
import io.kestra.core.http.HttpResponse;
import io.kestra.core.http.client.HttpClientResponseException;
import io.kestra.core.models.annotations.PluginProperty;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.RunnableTask;
import io.kestra.core.runners.RunContext;
import io.kestra.plugin.runpod.AbstractRunPodTask;
import io.kestra.plugin.runpod.ResourceId;
import io.kestra.plugin.runpod.models.Pod;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.ToString;
import lombok.experimental.SuperBuilder;

import java.util.Map;

@SuperBuilder
@ToString
@EqualsAndHashCode
@Getter
@NoArgsConstructor
public abstract class AbstractPodActionTask extends AbstractRunPodTask implements RunnableTask<Pod> {

    @Schema(title = "Pod ID", description = """
        ID of the RunPod Pod whose state will change.
        """)
    @NotNull
    @PluginProperty(group = "main")
    private Property<String> podId;

    protected abstract String action();

    protected abstract String conflictMessage();

    @Override
    public final Pod run(RunContext runContext) throws Exception {
        var rPodId = requireRendered(runContext, podId, String.class, "Pod ID");
        var rEncodedPodId = ResourceId.encodePathSegment(rPodId, "Pod");

        var request = HttpRequest.builder()
            .method("POST")
            .uri(controlPlaneUri(runContext, "/v2/pods/" + rEncodedPodId + "/action"))
            .addHeader("Accept", "application/json")
            .body(HttpRequest.JsonRequestBody.of(Map.of("action", action())))
            .build();

        HttpResponse<Pod> response;
        try {
            response = execute(runContext, request, Pod.class);
        } catch (HttpClientResponseException error) {
            if (error.getResponse() != null) {
                var status = error.getResponse().getStatus().getCode();
                if (status == 404) {
                    throw new HttpClientResponseException("RunPod Pod not found (404). Check podId.", error.getResponse());
                }
                if (status == 409) {
                    throw new HttpClientResponseException(conflictMessage(), error.getResponse());
                }
            }
            throw error;
        }
        if (response.getStatus().getCode() != 200) {
            throw new IllegalStateException("Unexpected RunPod Pod " + action() + " response status: " + response.getStatus().getCode());
        }

        var result = response.getBody();
        if (result == null) {
            throw new IllegalStateException("RunPod returned an empty Pod response");
        }
        if (result.getId() == null || result.getId().isBlank()) {
            throw new IllegalStateException("RunPod Pod response is missing id");
        }

        runContext.logger().info("{} action for RunPod Pod {} returned status {}", action(), result.getId(), result.getStatus());
        return result;
    }
}
