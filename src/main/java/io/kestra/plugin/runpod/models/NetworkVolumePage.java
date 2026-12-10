package io.kestra.plugin.runpod.models;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.List;

@JsonIgnoreProperties(ignoreUnknown = true)
@Schema(title = "RunPod network volume page", description = """
    One page of network volumes and its cursor metadata returned by RunPod.
    """)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class NetworkVolumePage {
    @Schema(title = "Network volumes", description = """
        Network volumes returned in this page.
        """)
    private List<NetworkVolume> networkVolumes;

    @Schema(title = "Pagination", description = """
        Cursor metadata for fetching the next page.
        """)
    private Pagination pagination;
}
