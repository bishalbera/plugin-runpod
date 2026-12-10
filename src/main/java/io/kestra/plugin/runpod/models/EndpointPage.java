package io.kestra.plugin.runpod.models;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.List;

@JsonIgnoreProperties(ignoreUnknown = true)
@Schema(title = "RunPod serverless endpoint page", description = """
    One page of endpoints and its cursor metadata returned by RunPod.
    """)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class EndpointPage {
    @Schema(title = "Endpoints", description = """
        Serverless endpoints returned in this page.
        """)
    private List<Endpoint> endpoints;

    @Schema(title = "Pagination", description = """
        Cursor metadata for fetching the next page.
        """)
    private Pagination pagination;
}
