package io.kestra.plugin.runpod.volumes;

import com.fasterxml.jackson.core.JsonProcessingException;
import io.kestra.core.http.HttpRequest;
import io.kestra.core.http.client.HttpClientResponseException;
import io.kestra.core.models.annotations.Example;
import io.kestra.core.models.annotations.Plugin;
import io.kestra.core.models.annotations.PluginProperty;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.RunnableTask;
import io.kestra.core.runners.RunContext;
import io.kestra.core.serializers.JacksonMapper;
import io.kestra.plugin.runpod.AbstractRunPodTask;
import io.kestra.plugin.runpod.models.NetworkVolume;
import io.kestra.plugin.runpod.models.VolumeType;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Max;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.ToString;
import lombok.experimental.SuperBuilder;

import java.time.Duration;
import java.util.LinkedHashMap;

@SuperBuilder
@ToString
@EqualsAndHashCode
@Getter
@NoArgsConstructor
@Schema(
    title = "Create a RunPod network volume",
    description = """
        Creates a billable persistent network volume. It keeps incurring storage charges until deleted, and RunPod does not allow deletion during its first five minutes. The API key must have the volumes:write scope.
        """
)
@Plugin(
    examples = {
        @Example(
            title = "Create a RunPod network volume",
            full = true,
            code = """
                id: runpod_create_network_volume
                namespace: company.team

                tasks:
                  - id: create_volume
                    type: io.kestra.plugin.runpod.volumes.Create
                    apiKey: "{{ secret('RUNPOD_API_KEY') }}"
                    name: training-dataset
                    dataCenter: US-KS-2
                    size: 50
                  - id: log_volume
                    type: io.kestra.plugin.core.log.Log
                    message: "Created volume {{ outputs.create_volume.id }} in {{ outputs.create_volume.dataCenter }}"
                """
        )
    }
)
public class Create extends AbstractRunPodTask implements RunnableTask<NetworkVolume> {
    @Schema(title = "Volume name", description = """
        Human-readable name for the network volume. Names do not have to be unique.
        """)
    @NotNull
    @PluginProperty(group = "main")
    private Property<String> name;

    @Schema(title = "Size in GB", minimum = "10", maximum = "4096", description = """
        Storage capacity to allocate, from 10 to 4096 GB.
        """)
    @NotNull
    @PluginProperty(group = "main")
    private Property<@Min(10) @Max(4096) Integer> size;

    @Schema(title = "Data center", description = """
        RunPod data center in which to create the volume, such as US-KS-2.
        """)
    @NotNull
    @PluginProperty(group = "main")
    private Property<String> dataCenter;

    @Schema(title = "Storage tier", description = """
        Optional STANDARD or HIGH_PERFORMANCE. When omitted, RunPod uses the data center's default tier.
        """)
    @PluginProperty(group = "main")
    private Property<VolumeType> volumeType;

    @Override
    public NetworkVolume run(RunContext runContext) throws Exception {
        var rName = requireRendered(runContext, name, String.class, "Volume name");
        var rSize = requireRendered(runContext, size, Integer.class, "Size in GB");
        var rDataCenter = requireRendered(runContext, dataCenter, String.class, "Data center");
        var rType = volumeType == null ? null : runContext.render(volumeType).as(VolumeType.class).orElse(null);

        if (rName.isBlank()) {
            throw new IllegalArgumentException("Volume name must not be blank");
        }
        if (rSize < 10 || rSize > 4096) {
            throw new IllegalArgumentException("Size in GB must be between 10 and 4096");
        }
        if (rDataCenter.isBlank()) {
            throw new IllegalArgumentException("Data center must not be blank");
        }

        var payload = new LinkedHashMap<String, Object>();
        payload.put("name", rName);
        payload.put("size", rSize);
        payload.put("dataCenter", rDataCenter);
        if (rType != null) {
            payload.put("type", rType.name());
        }
        var request = HttpRequest.builder()
            .method("POST")
            .uri(controlPlaneUri(runContext, "/v2/network-volumes"))
            .addHeader("Accept", "application/json")
            .body(nonRepeatableJsonBody(payload))
            .build();

        try (var client = openClient(runContext, Duration.ofSeconds(30), true)) {
            var response = execute(client, request, String.class);
            var status = response.getStatus().getCode();
            if (status != 201) {
                var detail = switch (status) {
                    case 400, 422 -> "Check name, size, dataCenter, and type.";
                    case 401 -> "Check the API key.";
                    case 403 -> "Check the API key's volumes:write scope.";
                    case 409 -> "The requested size may exceed the account's network volume limit or storage may not be included in its plan.";
                    case 429 -> "Check Retry-After before making another create request.";
                    default -> "If the request may have reached RunPod, check existing network volumes before creating another.";
                };
                throw new HttpClientResponseException("RunPod network volume create failed (" + status + "). " + detail, response);
            }

            if (response.getBody() == null || response.getBody().isBlank()) {
                throw new IllegalStateException("RunPod returned an empty network volume create response. Check existing volumes before retrying.");
            }
            NetworkVolume result;
            try {
                result = JacksonMapper.ofJson(false).readValue(response.getBody(), NetworkVolume.class);
            } catch (JsonProcessingException error) {
                throw new IllegalStateException("RunPod returned a malformed network volume create response. Check existing volumes before retrying.", error);
            }
            if (result == null || result.getId() == null || result.getId().isBlank()) {
                throw new IllegalStateException("RunPod network volume create response is missing id. Check existing volumes before retrying.");
            }

            runContext.logger().info("Created RunPod network volume {} in {}", result.getId(), rDataCenter);
            return result;
        }
    }
}
