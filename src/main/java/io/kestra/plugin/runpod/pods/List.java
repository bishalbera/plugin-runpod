package io.kestra.plugin.runpod.pods;

import io.kestra.core.http.HttpRequest;
import io.kestra.core.models.annotations.Example;
import io.kestra.core.models.annotations.Plugin;
import io.kestra.core.models.annotations.PluginProperty;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.RunnableTask;
import io.kestra.core.models.tasks.common.FetchType;
import io.kestra.core.runners.RunContext;
import io.kestra.plugin.runpod.AbstractRunPodTask;
import io.kestra.plugin.runpod.RunPodPagination;
import io.kestra.plugin.runpod.models.Pod;
import io.kestra.plugin.runpod.models.PodPage;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Max;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.ToString;
import lombok.experimental.SuperBuilder;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

@SuperBuilder
@ToString
@EqualsAndHashCode
@Getter
@NoArgsConstructor
@Schema(
    title = "List RunPod Pods",
    description = """
        Lists Pods across all cursor pages. Cluster member Pods are excluded unless includeClusterPods is true. The API key must have the pods:read scope.
        """
)
@Plugin(
    examples = {
        @Example(
            title = "List and store RunPod Pods",
            full = true,
            code = """
                id: runpod_list_pods
                namespace: company.team

                tasks:
                  - id: list_pods
                    type: io.kestra.plugin.runpod.pods.List
                    apiKey: "{{ secret('RUNPOD_API_KEY') }}"
                    fetchType: STORE
                    limit: 100
                  - id: log_results
                    type: io.kestra.plugin.core.log.Log
                    message: "Stored {{ outputs.list_pods.size }} Pods at {{ outputs.list_pods.uri }}"
                """
        )
    }
)
public class List extends AbstractRunPodTask implements RunnableTask<List.Output> {
    @Schema(title = "Page size", minimum = "1", maximum = "1000", description = """
        Number of Pods requested per API call, from 1 to 1000. Defaults to 100.
        """)
    @Builder.Default
    @PluginProperty(group = "processing")
    private Property<@Min(1) @Max(1000) Integer> limit = Property.ofValue(100);

    @Schema(title = "Include cluster Pods", description = """
        Whether to include Pods that belong to RunPod Clusters. Defaults to false.
        """)
    @Builder.Default
    @PluginProperty(group = "processing")
    private Property<Boolean> includeClusterPods = Property.ofValue(false);

    @Schema(title = "How to fetch the results", description = """
        FETCH returns all Pods, FETCH_ONE returns the first Pod, STORE writes Pods to Kestra internal storage, and NONE returns only the count. Defaults to FETCH.
        """)
    @Builder.Default
    @PluginProperty(group = "processing")
    private Property<FetchType> fetchType = Property.ofValue(FetchType.FETCH);

    @Override
    public Output run(RunContext runContext) throws Exception {
        int rPageSize = requireRendered(runContext, limit, Integer.class, "Page size");
        if (rPageSize < 1 || rPageSize > 1000) {
            throw new IllegalArgumentException("Page size must be between 1 and 1000");
        }
        boolean rIncludeClusters = requireRendered(runContext, includeClusterPods, Boolean.class, "Include cluster Pods");
        var rFetchType = requireRendered(runContext, fetchType, FetchType.class, "Fetch type");
        RunPodPagination.Result<Pod> result;
        try (var client = openClient(runContext)) {
            result = RunPodPagination.fetch(runContext, rFetchType, "Pod", cursor -> {
                var path = "/v2/pods?limit=" + rPageSize + "&includeClusterPods=" + rIncludeClusters;
                if (cursor != null) {
                    path += "&cursor=" + URLEncoder.encode(cursor, StandardCharsets.UTF_8);
                }

                var request = HttpRequest.builder()
                    .method("GET")
                    .uri(controlPlaneUri(runContext, path))
                    .addHeader("Accept", "application/json")
                    .build();

                var response = execute(client, request, PodPage.class);
                if (response.getStatus().getCode() != 200) {
                    throw new IllegalStateException("Unexpected RunPod Pod list response status: " + response.getStatus().getCode());
                }

                var page = response.getBody();
                return page == null ? null : new RunPodPagination.Page<>(page.getPods(), page.getPagination());
            });
        }
        runContext.logger().info("Listed {} RunPod Pods", result.size());
        return Output.builder().rows(result.rows()).row(result.row()).size(result.size()).uri(result.uri()).build();
    }

    @Builder
    @Getter
    public static class Output implements io.kestra.core.models.tasks.Output {
        @Schema(title = "Fetched Pods", description = """
            Populated when fetchType is FETCH.
            """)
        private final java.util.List<Pod> rows;

        @Schema(title = "First Pod", description = """
            Populated when fetchType is FETCH_ONE.
            """)
        private final Pod row;

        @Schema(title = "Number of Pods", description = """
            Number of Pods returned for FETCH or FETCH_ONE, stored for STORE, or counted for NONE.
            """)
        private final Long size;

        @Schema(title = "Stored data URI", description = """
            Populated when fetchType is STORE; points to an Ion file in Kestra internal storage.
            """)
        private final URI uri;
    }
}
