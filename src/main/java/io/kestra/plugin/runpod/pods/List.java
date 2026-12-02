package io.kestra.plugin.runpod.pods;

import io.kestra.core.http.HttpRequest;
import io.kestra.core.models.annotations.Example;
import io.kestra.core.models.annotations.Plugin;
import io.kestra.core.models.annotations.PluginProperty;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.RunnableTask;
import io.kestra.core.runners.RunContext;
import io.kestra.plugin.runpod.AbstractRunPodTask;
import io.kestra.plugin.runpod.models.Pagination;
import io.kestra.plugin.runpod.models.PodPage;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.ToString;
import lombok.experimental.SuperBuilder;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

@SuperBuilder
@ToString
@EqualsAndHashCode
@Getter
@NoArgsConstructor
@Schema(
    title = "List RunPod Pods",
    description = "Returns one page of Pods and the cursor for the next page. Cluster member Pods are excluded unless includeClusterPods is true. The API key must have the pods:read scope."
)
@Plugin(
    examples = {
        @Example(
            title = "List RunPod Pods",
            full = true,
            code = """
                id: runpod_list_pods
                namespace: company.team

                tasks:
                  - id: list_pods
                    type: io.kestra.plugin.runpod.pods.List
                    apiKey: "{{ secret('RUNPOD_API_KEY') }}"
                """
        )
    }
)
public class List extends AbstractRunPodTask implements RunnableTask<PodPage> {

    @Schema(title = "Page size", description = "Number of Pods requested in this page, from 1 to 1000. Defaults to 100.")
    @Builder.Default
    @PluginProperty(dynamic = true, group = "processing")
    private Property<Integer> limit = Property.ofValue(100);

    @Schema(title = "Include cluster Pods", description = "Whether to include Pods that belong to RunPod Clusters. Defaults to false.")
    @Builder.Default
    @PluginProperty(dynamic = true, group = "processing")
    private Property<Boolean> includeClusterPods = Property.ofValue(false);

    @Schema(title = "Cursor", description = "Cursor returned by a previous List execution. Omit it to fetch the first page.")
    @PluginProperty(dynamic = true, group = "processing")
    private Property<String> cursor;

    @Override
    public PodPage run(RunContext runContext) throws Exception {
        int pageSize = requireRendered(runContext, limit, Integer.class, "Page size");
        if (pageSize < 1 || pageSize > 1000) {
            throw new IllegalArgumentException("Page size must be between 1 and 1000");
        }
        boolean includeClusters = requireRendered(runContext, includeClusterPods, Boolean.class, "Include cluster Pods");

        String renderedCursor = cursor == null ? null : requireRendered(runContext, cursor, String.class, "Cursor");
        if (renderedCursor != null && renderedCursor.isBlank()) {
            throw new IllegalArgumentException("Cursor must not be blank");
        }
        String path = "/v2/pods?limit=" + pageSize + "&includeClusterPods=" + includeClusters;
        if (renderedCursor != null) {
            path += "&cursor=" + URLEncoder.encode(renderedCursor, StandardCharsets.UTF_8);
        }

        HttpRequest request = HttpRequest.builder()
            .method("GET")
            .uri(controlPlaneUri(runContext, path))
            .addHeader("Accept", "application/json")
            .build();

        var response = execute(runContext, request, PodPage.class);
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
        if (pagination.getHasNextPage() &&
            (pagination.getNextCursor() == null || pagination.getNextCursor().isBlank())) {
            throw new IllegalStateException("RunPod reported another Pod page without a next cursor");
        }

        return page;
    }
}
