package io.kestra.plugin.runpod.models;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import io.kestra.core.models.tasks.Output;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;
import lombok.Value;
import lombok.extern.jackson.Jacksonized;

import java.util.List;

@JsonIgnoreProperties(ignoreUnknown = true)
@Schema(title = "RunPod GPU catalog", description = """
    GPU types and their availability for the requested deployment context.
    """)
@Value
@Builder
@Jacksonized
public class GpuCatalog implements Output {
    @Schema(title = "GPU types", description = """
        GPU catalog entries returned by RunPod; may be empty.
        """)
    private List<GpuType> gpus;
}
