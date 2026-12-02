package io.kestra.plugin.runpod.models;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import io.kestra.core.models.tasks.Output;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.List;

@JsonIgnoreProperties(ignoreUnknown = true)
@Schema(title = "RunPod Pod page", description = "One page of Pods and its cursor metadata returned by RunPod.")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class PodPage implements Output {
    @Schema(title = "Pods", description = "Pods returned in this page.")
    private List<Pod> pods;

    @Schema(title = "Pagination", description = "Cursor metadata for fetching the next page.")
    private Pagination pagination;
}
