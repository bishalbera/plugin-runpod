package io.kestra.plugin.runpod.gpu;

import io.kestra.core.http.HttpRequest;
import io.kestra.core.models.annotations.Example;
import io.kestra.core.models.annotations.Plugin;
import io.kestra.core.models.annotations.PluginProperty;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.RunnableTask;
import io.kestra.core.runners.RunContext;
import io.kestra.plugin.runpod.AbstractRunPodTask;
import io.kestra.plugin.runpod.models.GpuCatalog;
import io.kestra.plugin.runpod.models.GpuCloud;
import io.kestra.plugin.runpod.models.GpuProduct;
import io.kestra.plugin.runpod.models.GpuType;
import io.kestra.plugin.runpod.validation.IntegerRange;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Builder;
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
    title = "List RunPod GPU types",
    description = """
        Lists GPU types, prices, and current availability for an explicit deployment product. Requires the catalog:read API key scope. Availability is a snapshot and does not reserve capacity.
        """
)
@Plugin(
    examples = {
        @Example(
            title = "List GPUs available for two-GPU pods",
            full = true,
            code = """
                id: runpod_list_gpus
                namespace: company.team

                tasks:
                  - id: list_gpus
                    type: io.kestra.plugin.runpod.gpu.List
                    apiKey: "{{ secret('RUNPOD_API_KEY') }}"
                    product: POD
                    count: 2
                    cloud: SECURE
                  - id: log_result
                    type: io.kestra.plugin.core.log.Log
                    message: "RunPod GPU catalog retrieved"
                """
        )
    }
)
public class List extends AbstractRunPodTask implements RunnableTask<GpuCatalog> {
    @Schema(title = "Product", description = """
        Deployment context for availability: POD, CLUSTER, or SERVERLESS. Required because stock varies by product.
        """)
    @NotNull
    @PluginProperty(group = "main")
    private Property<GpuProduct> product;

    @Schema(title = "GPU count", minimum = "1", description = """
        Number of GPUs required by a deployment, at least 1. Defaults to 1.
        """)
    @NotNull
    @Builder.Default
    @PluginProperty(group = "main")
    @IntegerRange(min = 1)
    private Property<Integer> count = Property.ofValue(1);

    @Schema(title = "Cloud", description = """
        Cloud context for availability: SECURE or COMMUNITY. Defaults to SECURE.
        """)
    @NotNull
    @Builder.Default
    @PluginProperty(group = "main")
    private Property<GpuCloud> cloud = Property.ofValue(GpuCloud.SECURE);

    @Override
    public GpuCatalog run(RunContext runContext) throws Exception {
        var rProduct = requireRendered(runContext, product, GpuProduct.class, "Product");
        int rCount = requireRendered(runContext, count, Integer.class, "GPU count");
        var rCloud = requireRendered(runContext, cloud, GpuCloud.class, "Cloud");
        if (rCount < 1) {
            throw new IllegalArgumentException("GPU count must be at least 1");
        }

        var request = HttpRequest.builder()
            .method("GET")
            .uri(controlPlaneUri(runContext, "/v2/catalog/gpus?include=AVAILABILITY&product=" + rProduct +
                "&count=" + rCount + "&cloud=" + rCloud))
            .addHeader("Accept", "application/json")
            .build();

        var response = execute(runContext, request, GpuCatalog.class);
        if (response.getStatus().getCode() != 200) {
            throw new IllegalStateException("Unexpected RunPod GPU catalog response status: " + response.getStatus().getCode());
        }
        var catalog = response.getBody();
        if (catalog == null || catalog.getGpus() == null) {
            throw new IllegalStateException("RunPod GPU catalog response is missing gpus");
        }
        for (GpuType gpu : catalog.getGpus()) {
            if (gpu == null || gpu.getId() == null || gpu.getId().isBlank() ||
                gpu.getPrice() == null || gpu.getAvailability() == null || gpu.getAvailability().isBlank()) {
                throw new IllegalStateException("RunPod GPU catalog entry is missing id, price, or availability");
            }
        }
        runContext.logger().info("Listed {} RunPod GPU types for product {}", catalog.getGpus().size(), rProduct);
        return catalog;
    }
}
