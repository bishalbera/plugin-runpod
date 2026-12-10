package io.kestra.plugin.runpod.models;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@JsonIgnoreProperties(ignoreUnknown = true)
@Schema(title = "RunPod pagination", description = """
    Cursor metadata returned by a paginated RunPod API request.
    """)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class Pagination {
    @Schema(title = "Next cursor", description = """
        Cursor for the next request, or null on the last page.
        """)
    private String nextCursor;

    @Schema(title = "Has next page", description = """
        Whether another page of results exists.
        """)
    private Boolean hasNextPage;
}
