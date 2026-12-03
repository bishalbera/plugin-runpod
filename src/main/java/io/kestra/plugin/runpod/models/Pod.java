package io.kestra.plugin.runpod.models;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import io.kestra.core.models.tasks.Output;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;
import lombok.Value;
import lombok.extern.jackson.Jacksonized;

@JsonIgnoreProperties(ignoreUnknown = true)
@Schema(title = "RunPod Pod", description = "Selected Pod details returned by RunPod.")
@Value
@Builder
@Jacksonized
public class Pod implements Output {
    @Schema(title = "Pod ID", description = "Unique identifier of the Pod.")
    private String id;

    @Schema(title = "Pod name", description = "Name of the Pod.")
    private String name;

    @Schema(title = "Pod status", description = "Lifecycle status reported by RunPod, such as RUNNING or EXITED.")
    private String status;
}
