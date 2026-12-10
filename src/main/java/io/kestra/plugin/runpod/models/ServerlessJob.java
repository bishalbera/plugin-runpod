package io.kestra.plugin.runpod.models;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import io.kestra.core.models.tasks.Output;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;
import lombok.ToString;
import lombok.Value;
import lombok.extern.jackson.Jacksonized;

import java.net.URI;

@JsonIgnoreProperties(ignoreUnknown = true)
@Schema(title = "RunPod serverless job", description = """
    Job identity, execution state, and optional result returned by RunPod.
    """)
@Value
@Builder(toBuilder = true)
@Jacksonized
public class ServerlessJob implements Output {
    @Schema(title = "Job ID", description = """
        Identifier used to check or cancel the submitted job.
        """)
    private String id;

    @Schema(title = "Job status", description = """
        RunPod state such as IN_QUEUE, IN_PROGRESS, COMPLETED, FAILED, CANCELLED, or TIMED_OUT.
        """)
    private String status;

    @Schema(title = "Job output", description = """
        Arbitrary JSON result returned when the job completes; may contain sensitive workload data.
        """)
    @ToString.Exclude
    private Object output;

    @Schema(title = "Stored job output URI", description = """
        Kestra internal storage URI when a large JSON result is stored instead of embedded in the execution output.
        """)
    private URI outputUri;

    @Schema(title = "Queue delay in milliseconds", description = """
        Time spent waiting in the queue, when reported by RunPod.
        """)
    private Long delayTime;

    @Schema(title = "Execution time in milliseconds", description = """
        Time spent executing, when reported by RunPod.
        """)
    private Long executionTime;
}
