package io.kestra.plugin.runpod.models;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;
import lombok.Value;
import lombok.extern.jackson.Jacksonized;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

@JsonIgnoreProperties(ignoreUnknown = true)
@Schema(title = "RunPod GPU type", description = """
    GPU catalog entry with list prices and availability for the requested deployment context.
    """)
@Value
@Builder
@Jacksonized
public class GpuType {
    @Schema(title = "GPU type ID", description = """
        Identifier used as gpu.id when creating a pod.
        """)
    private String id;

    @Schema(title = "GPU name", description = """
        Human-readable GPU name.
        """)
    private String name;

    @Schema(title = "Serverless pool", description = """
        Serverless pool ID, or null when this GPU is not in a serverless pool.
        """)
    private String pool;

    @Schema(title = "Manufacturer", description = """
        GPU manufacturer, such as NVIDIA or AMD.
        """)
    private String manufacturer;

    @Schema(title = "GPU memory in GB", description = """
        Video memory per GPU in gigabytes.
        """)
    private Integer memory;

    @Schema(title = "Secure cloud offering", description = """
        Whether this GPU type is offered on secure cloud; this is not current stock.
        """)
    private Boolean secure;

    @Schema(title = "Community cloud offering", description = """
        Whether this GPU type is offered on community cloud; this is not current stock.
        """)
    private Boolean community;

    @Schema(title = "List prices", description = """
        USD prices per GPU by secure, community, and optionally serverless context. These are not account-specific billed rates.
        """)
    private Map<String, BigDecimal> price;

    @Schema(title = "Maximum GPU counts", description = """
        Largest supported pod GPU count by cloud; this is a machine limit, not current stock.
        """)
    private Map<String, Integer> maxCount;

    @Schema(title = "Availability", description = """
        Current stock category for the requested product, count, and cloud: NONE, LOW, MEDIUM, or HIGH.
        """)
    private String availability;

    @Schema(title = "Data center availability", description = """
        GPU availability by data center when the requested configuration is offered there.
        """)
    private List<DataCenterAvailability> dataCenters;

    @JsonIgnoreProperties(ignoreUnknown = true)
    @Schema(title = "GPU data center availability", description = """
        Availability of a GPU type in a RunPod data center.
        """)
    @Value
    @Builder
    @Jacksonized
    public static class DataCenterAvailability {
        @Schema(title = "Data center ID", description = """
            RunPod data center identifier.
            """)
        private String id;

        @Schema(title = "Data center name", description = """
            Human-readable data center name.
            """)
        private String name;

        @Schema(title = "Data center availability", description = """
            Current stock category: NONE, LOW, MEDIUM, or HIGH.
            """)
        private String availability;
    }
}
