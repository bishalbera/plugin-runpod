package io.kestra.plugin.runpod.models;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import io.kestra.core.models.tasks.Output;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;
import lombok.Value;
import lombok.extern.jackson.Jacksonized;

import java.util.Map;

@JsonIgnoreProperties(ignoreUnknown = true)
@Schema(title = "RunPod serverless endpoint", description = """
    Endpoint identity, routing type, and request URLs returned by RunPod.
    """)
@Value
@Builder
@Jacksonized
public class Endpoint implements Output {
    @Schema(title = "Endpoint ID", description = """
        Unique identifier of the serverless endpoint.
        """)
    private String id;

    @Schema(title = "Endpoint name", description = """
        Human-readable name of the endpoint.
        """)
    private String name;

    @Schema(title = "Endpoint type", description = """
        Routing type, such as QUEUE or LOAD_BALANCER.
        """)
    private String type;

    @Schema(title = "Request URLs", description = """
        Queue endpoints expose job URLs; load-balancing endpoints expose base and health URLs.
        """)
    private Map<String, String> requestUrls;
}
