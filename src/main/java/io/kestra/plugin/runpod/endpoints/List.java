package io.kestra.plugin.runpod.endpoints;

import io.kestra.core.http.HttpRequest;
import io.kestra.core.http.HttpResponse;
import io.kestra.core.http.client.HttpClient;
import io.kestra.core.models.annotations.Example;
import io.kestra.core.models.annotations.Plugin;
import io.kestra.core.models.annotations.PluginProperty;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.RunnableTask;
import io.kestra.core.models.tasks.common.FetchType;
import io.kestra.core.runners.RunContext;
import io.kestra.core.serializers.FileSerde;
import io.kestra.plugin.runpod.AbstractRunPodTask;
import io.kestra.plugin.runpod.models.Endpoint;
import io.kestra.plugin.runpod.models.EndpointPage;
import io.kestra.plugin.runpod.models.Pagination;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.ToString;
import lombok.experimental.SuperBuilder;

import java.io.BufferedOutputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;

@SuperBuilder
@ToString
@EqualsAndHashCode
@Getter
@NoArgsConstructor
@Schema(
    title = "List RunPod serverless endpoints",
    description = "Lists serverless endpoints across all cursor pages. The API key must have the serverless:read scope."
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
    private static final int MAX_PAGES = 10_000;

    @Schema(title = "Page size", description = "Number of endpoints requested per API call, from 1 to 1000. Defaults to 100.")
    @NotNull
    @Builder.Default
    @PluginProperty(group = "processing")
    private Property<Integer> limit = Property.ofValue(100);

    @Schema(title = "How to fetch the results", description = "FETCH returns all endpoints, FETCH_ONE returns the first endpoint, STORE writes endpoints to Kestra internal storage, and NONE returns only the count. Defaults to FETCH.")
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
        FetchType rFetchType = requireRendered(runContext, fetchType, FetchType.class, "Fetch type");

        java.util.List<Endpoint> rows = rFetchType == FetchType.FETCH ? new ArrayList<>() : null;
        Endpoint row = null;
        long size = 0;
        String cursor = null;
        Set<String> seenCursors = new HashSet<>();
        Path storedFile = rFetchType == FetchType.STORE ? runContext.workingDir().createTempFile(".ion").toFile().toPath() : null;

        try (HttpClient client = openClient(runContext);
             OutputStream storedRows = storedFile == null ? null :
                 new BufferedOutputStream(Files.newOutputStream(storedFile), FileSerde.BUFFER_SIZE)) {
            int pageCount = 0;
            while (true) {
                if (++pageCount > MAX_PAGES) {
                    throw new IllegalStateException("RunPod serverless endpoint listing exceeded " + MAX_PAGES + " pages");
                }

                String path = "/v2/serverless?limit=" + rPageSize;
                if (cursor != null) {
                    path += "&cursor=" + URLEncoder.encode(cursor, StandardCharsets.UTF_8);
                }
                HttpRequest request = HttpRequest.builder()
                    .method("GET")
                    .uri(controlPlaneUri(runContext, path))
                    .addHeader("Accept", "application/json")
                    .build();

                HttpResponse<EndpointPage> response = execute(client, request, EndpointPage.class);
                if (response.getStatus().getCode() != 200) {
                    throw new IllegalStateException("Unexpected RunPod serverless endpoint list response status: " + response.getStatus().getCode());
                }

                EndpointPage page = response.getBody();
                if (page == null || page.getEndpoints() == null || page.getPagination() == null) {
                    throw new IllegalStateException("RunPod returned a serverless endpoint page missing endpoints or pagination");
                }
                Pagination pagination = page.getPagination();
                if (pagination.getHasNextPage() == null) {
                    throw new IllegalStateException("RunPod returned serverless endpoint pagination without hasNextPage");
                }

                if (rFetchType == FetchType.FETCH_ONE && !page.getEndpoints().isEmpty()) {
                    row = page.getEndpoints().getFirst();
                    size = 1;
                    break;
                }
                for (Endpoint endpoint : page.getEndpoints()) {
                    if (rFetchType == FetchType.FETCH) {
                        rows.add(endpoint);
                    } else if (rFetchType == FetchType.STORE) {
                        FileSerde.write(storedRows, endpoint);
                    }
                    size++;
                }

                if (!pagination.getHasNextPage()) {
                    break;
                }
                String nextCursor = pagination.getNextCursor();
                if (nextCursor == null || nextCursor.isBlank()) {
                    throw new IllegalStateException("RunPod reported another serverless endpoint page without a next cursor");
                }
                if (!seenCursors.add(nextCursor)) {
                    throw new IllegalStateException("RunPod repeated a serverless endpoint pagination cursor");
                }
                cursor = nextCursor;
            }
        }

        URI uri = storedFile == null ? null : runContext.storage().putFile(storedFile.toFile());
        runContext.logger().info("Listed {} RunPod serverless endpoints", size);
        return Output.builder().rows(rows).row(row).size(size).uri(uri).build();
    }

    @Builder
    @Getter
    public static class Output implements io.kestra.core.models.tasks.Output {
        @Schema(title = "Fetched endpoints", description = "Populated when fetchType is FETCH.")
        private final java.util.List<Endpoint> rows;

        @Schema(title = "First endpoint", description = "Populated when fetchType is FETCH_ONE.")
        private final Endpoint row;

        @Schema(title = "Number of endpoints", description = "Number of endpoints fetched for FETCH or FETCH_ONE, stored for STORE, or counted for NONE.")
        private final Long size;

        @Schema(title = "Stored data URI", description = "Populated when fetchType is STORE; points to an Ion file in Kestra internal storage.")
        private final URI uri;
    }
}
