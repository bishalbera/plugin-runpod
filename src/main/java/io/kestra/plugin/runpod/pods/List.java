package io.kestra.plugin.runpod.pods;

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
import io.kestra.plugin.runpod.models.Pagination;
import io.kestra.plugin.runpod.models.Pod;
import io.kestra.plugin.runpod.models.PodPage;
import io.swagger.v3.oas.annotations.media.Schema;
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
    title = "List RunPod Pods",
    description = "Lists Pods across all cursor pages. Cluster member Pods are excluded unless includeClusterPods is true. The API key must have the pods:read scope."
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
    private static final int MAX_PAGES = 10_000;

    @Schema(title = "Page size", description = "Number of Pods requested per API call, from 1 to 1000. Defaults to 100.")
    @Builder.Default
    @PluginProperty(dynamic = true, group = "processing")
    private Property<Integer> limit = Property.ofValue(100);

    @Schema(title = "Include cluster Pods", description = "Whether to include Pods that belong to RunPod Clusters. Defaults to false.")
    @Builder.Default
    @PluginProperty(dynamic = true, group = "processing")
    private Property<Boolean> includeClusterPods = Property.ofValue(false);

    @Schema(title = "How to fetch the results", description = "FETCH returns all Pods, FETCH_ONE returns the first Pod, STORE writes Pods to Kestra internal storage, and NONE returns only the count. Defaults to FETCH.")
    @Builder.Default
    @PluginProperty(group = "processing")
    private Property<FetchType> fetchType = Property.ofValue(FetchType.FETCH);

    @Override
    public Output run(RunContext runContext) throws Exception {
        int pageSize = requireRendered(runContext, limit, Integer.class, "Page size");
        if (pageSize < 1 || pageSize > 1000) {
            throw new IllegalArgumentException("Page size must be between 1 and 1000");
        }
        boolean includeClusters = requireRendered(runContext, includeClusterPods, Boolean.class, "Include cluster Pods");
        FetchType rFetchType = requireRendered(runContext, fetchType, FetchType.class, "Fetch type");

        java.util.List<Pod> rows = rFetchType == FetchType.FETCH ? new ArrayList<>() : null;
        Pod row = null;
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
                    throw new IllegalStateException("RunPod Pod listing exceeded " + MAX_PAGES + " pages");
                }

                String path = "/v2/pods?limit=" + pageSize + "&includeClusterPods=" + includeClusters;
                if (cursor != null) {
                    path += "&cursor=" + URLEncoder.encode(cursor, StandardCharsets.UTF_8);
                }

                HttpRequest request = HttpRequest.builder()
                    .method("GET")
                    .uri(controlPlaneUri(runContext, path))
                    .addHeader("Accept", "application/json")
                    .build();

                HttpResponse<PodPage> response = execute(client, request, PodPage.class);
                if (response.getStatus().getCode() != 200) {
                    throw new IllegalStateException("Unexpected RunPod Pod list response status: " + response.getStatus().getCode());
                }

                PodPage page = response.getBody();
                if (page == null || page.getPods() == null || page.getPagination() == null) {
                    throw new IllegalStateException("RunPod returned a Pod page missing Pods or pagination");
                }

                Pagination pagination = page.getPagination();
                if (pagination.getHasNextPage() == null) {
                    throw new IllegalStateException("RunPod returned Pod pagination without hasNextPage");
                }

                if (rFetchType == FetchType.FETCH_ONE && !page.getPods().isEmpty()) {
                    row = page.getPods().getFirst();
                    size = 1;
                    break;
                }

                for (Pod pod : page.getPods()) {
                    if (rFetchType == FetchType.FETCH) {
                        rows.add(pod);
                    } else if (rFetchType == FetchType.STORE) {
                        FileSerde.write(storedRows, pod);
                    }
                    size++;
                }

                if (!pagination.getHasNextPage()) {
                    break;
                }
                String nextCursor = pagination.getNextCursor();
                if (nextCursor == null || nextCursor.isBlank()) {
                    throw new IllegalStateException("RunPod reported another Pod page without a next cursor");
                }
                if (!seenCursors.add(nextCursor)) {
                    throw new IllegalStateException("RunPod repeated a Pod pagination cursor");
                }
                cursor = nextCursor;
            }
        }

        URI uri = storedFile == null ? null : runContext.storage().putFile(storedFile.toFile());
        runContext.logger().info("Listed {} RunPod Pods", size);
        return Output.builder().rows(rows).row(row).size(size).uri(uri).build();
    }

    @Builder
    @Getter
    public static class Output implements io.kestra.core.models.tasks.Output {
        @Schema(title = "Fetched Pods", description = "Populated when fetchType is FETCH.")
        private final java.util.List<Pod> rows;

        @Schema(title = "First Pod", description = "Populated when fetchType is FETCH_ONE.")
        private final Pod row;

        @Schema(title = "Number of Pods", description = "Number of Pods returned for FETCH or FETCH_ONE, stored for STORE, or counted for NONE.")
        private final Long size;

        @Schema(title = "Stored data URI", description = "Populated when fetchType is STORE; points to an Ion file in Kestra internal storage.")
        private final URI uri;
    }
}
