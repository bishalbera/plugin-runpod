package io.kestra.plugin.runpod.models;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import io.kestra.core.models.tasks.Output;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;
import lombok.Value;
import lombok.extern.jackson.Jacksonized;

@JsonIgnoreProperties(ignoreUnknown = true)
@Schema(title = "RunPod network volume", description = """
    A persistent network volume returned by RunPod, including its size, location, and storage tier.
    """)
@Value
@Builder
@Jacksonized
public class NetworkVolume implements Output {
    @Schema(title = "Network volume ID", description = """
        Unique identifier of the network volume.
        """)
    private String id;

    @Schema(title = "Network volume name", description = """
        Human-readable name of the network volume.
        """)
    private String name;

    @Schema(title = "Size in GB", description = """
        Allocated storage capacity in gigabytes.
        """)
    private Integer size;

    @Schema(title = "Data center", description = """
        RunPod data center where the volume is located.
        """)
    private String dataCenter;

    @Schema(title = "Storage tier", description = """
        Storage tier reported by RunPod, such as STANDARD or HIGH_PERFORMANCE.
        """)
    private String type;
}
