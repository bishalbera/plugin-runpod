package io.kestra.plugin.runpod.endpoints;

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
import io.kestra.plugin.runpod.models.Endpoint;
import io.kestra.plugin.runpod.models.EndpointPage;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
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
    title = "List RunPod serverless endpoints",
    description = """
        Lists serverless endpoints across all cursor pages. The API key must have the serverless:read scope.
        """
)
@Plugin(
    examples = {
        @Example(
            title = "List and store RunPod serverless endpoints",
            full = true,
            code = """
                id: runpod_list_endpoints
                namespace: company.team

                tasks:
                  - id: list_endpoints
                    type: io.kestra.plugin.runpod.endpoints.List
                    apiKey: "{{ secret('RUNPOD_API_KEY') }}"
                    fetchType: STORE
                    limit: 100
                  - id: log_results
                    type: io.kestra.plugin.core.log.Log
                    message: "Stored {{ outputs.list_endpoints.size }} endpoints at {{ outputs.list_endpoints.uri }}"
                """
        )
    }
)
public class List extends AbstractRunPodTask implements RunnableTask<List.Output> {
    @Schema(title = "Page size", minimum = "1", maximum = "1000", description = """
        Number of endpoints requested per API call, from 1 to 1000. Defaults to 100.
        """)
    @NotNull
    @Builder.Default
    @PluginProperty(group = "processing")
    private Property<@Min(1) @Max(1000) Integer> limit = Property.ofValue(100);

    @Schema(title = "How to fetch the results", description = """
        FETCH returns all endpoints, FETCH_ONE returns the first endpoint, STORE writes endpoints to Kestra internal storage, and NONE returns only the count. Defaults to FETCH.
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

        RunPodPagination.Result<Endpoint> result;
        try (var client = openClient(runContext)) {
            result = RunPodPagination.fetch(runContext, rFetchType, "serverless endpoint", cursor -> {
                var path = "/v2/serverless?limit=" + rPageSize;
                if (cursor != null) {
                    path += "&cursor=" + URLEncoder.encode(cursor, StandardCharsets.UTF_8);
                }
                var request = HttpRequest.builder()
                    .method("GET")
                    .uri(controlPlaneUri(runContext, path))
                    .addHeader("Accept", "application/json")
                    .build();

                var response = execute(client, request, EndpointPage.class);
                if (response.getStatus().getCode() != 200) {
                    throw new IllegalStateException("Unexpected RunPod serverless endpoint list response status: " + response.getStatus().getCode());
                }

                var page = response.getBody();
                return page == null ? null : new RunPodPagination.Page<>(page.getEndpoints(), page.getPagination());
            });
        }
        runContext.logger().info("Listed {} RunPod serverless endpoints", result.size());
        return Output.builder().rows(result.rows()).row(result.row()).size(result.size()).uri(result.uri()).build();
    }

    @Builder
    @Getter
    public static class Output implements io.kestra.core.models.tasks.Output {
        @Schema(title = "Fetched endpoints", description = """
            Populated when fetchType is FETCH.
            """)
        private final java.util.List<Endpoint> rows;

        @Schema(title = "First endpoint", description = """
            Populated when fetchType is FETCH_ONE.
            """)
        private final Endpoint row;

        @Schema(title = "Number of endpoints", description = """
            Number of endpoints fetched for FETCH or FETCH_ONE, stored for STORE, or counted for NONE.
            """)
        private final Long size;

        @Schema(title = "Stored data URI", description = """
            Populated when fetchType is STORE; points to an Ion file in Kestra internal storage.
            """)
        private final URI uri;
    }
}
