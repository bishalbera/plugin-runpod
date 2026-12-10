package io.kestra.plugin.runpod.volumes;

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
import io.kestra.plugin.runpod.models.NetworkVolume;
import io.kestra.plugin.runpod.models.NetworkVolumePage;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Max;
import lombok.*;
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
    title = "List RunPod network volumes",
    description = """
        Lists network volumes across all cursor pages. The API key must have the volumes:read scope.
        """
)
@Plugin(
    examples = {
        @Example(
            title = "List and store RunPod network volumes",
            full = true,
            code = """
                id: runpod_list_network_volumes
                namespace: company.team

                tasks:
                  - id: list_volumes
                    type: io.kestra.plugin.runpod.volumes.List
                    apiKey: "{{ secret('RUNPOD_API_KEY') }}"
                    fetchType: STORE
                    limit: 100
                  - id: log_results
                    type: io.kestra.plugin.core.log.Log
                    message: "Stored {{ outputs.list_volumes.size }} volumes at {{ outputs.list_volumes.uri }}"
                """
        )
    }
)
public class List extends AbstractRunPodTask implements RunnableTask<List.Output> {
    @Schema(title = "Page size", minimum = "1", maximum = "1000", description = """
        Number of network volumes requested per API call, from 1 to 1000. Defaults to 100.
        """)
    @NotNull
    @Builder.Default
    @PluginProperty(group = "processing")
    private Property<@Min(1) @Max(1000) Integer> limit = Property.ofValue(100);

    @Schema(title = "How to fetch the results", description = """
        FETCH returns all volumes, FETCH_ONE returns the first volume, STORE writes volumes to Kestra internal storage, and NONE returns only the count. Defaults to FETCH.
        """)
    @NotNull
    @Builder.Default
    @PluginProperty(group = "processing")
    private Property<FetchType> fetchType = Property.ofValue(FetchType.FETCH);

    @Override
    public Output run(RunContext runContext) throws Exception {
        int rPageSize = requireRendered(runContext, limit, Integer.class, "Page size");
        if (rPageSize < 1 || rPageSize > 1000) {
            throw new IllegalArgumentException("Page size must be between 1 and 1000");
        }
        var rFetchType = requireRendered(runContext, fetchType, FetchType.class, "Fetch type");

        RunPodPagination.Result<NetworkVolume> result;
        try (var client = openClient(runContext)) {
            result = RunPodPagination.fetch(runContext, rFetchType, "network volume", cursor -> {
                var path = "/v2/network-volumes?limit=" + rPageSize;
                if (cursor != null) {
                    path += "&cursor=" + URLEncoder.encode(cursor, StandardCharsets.UTF_8);
                }
                var request = HttpRequest.builder()
                    .method("GET")
                    .uri(controlPlaneUri(runContext, path))
                    .addHeader("Accept", "application/json")
                    .build();

                var response = execute(client, request, NetworkVolumePage.class);
                if (response.getStatus().getCode() != 200) {
                    throw new IllegalStateException("Unexpected RunPod network volume list response status: " + response.getStatus().getCode());
                }

                var page = response.getBody();
                return page == null ? null : new RunPodPagination.Page<>(page.getNetworkVolumes(), page.getPagination());
            });
        }
        runContext.logger().info("Listed {} RunPod network volumes", result.size());
        return Output.builder().rows(result.rows()).row(result.row()).size(result.size()).uri(result.uri()).build();
    }

    @Builder
    @Getter
    public static class Output implements io.kestra.core.models.tasks.Output {
        @Schema(title = "Fetched network volumes", description = """
            Populated when fetchType is FETCH.
            """)
        private final java.util.List<NetworkVolume> rows;

        @Schema(title = "First network volume", description = """
            Populated when fetchType is FETCH_ONE.
            """)
        private final NetworkVolume row;

        @Schema(title = "Number of network volumes", description = """
            Number of volumes fetched for FETCH or FETCH_ONE, stored for STORE, or counted for NONE.
            """)
        private final Long size;

        @Schema(title = "Stored data URI", description = """
            Populated when fetchType is STORE; points to an Ion file in Kestra internal storage.
            """)
        private final URI uri;
    }
}
