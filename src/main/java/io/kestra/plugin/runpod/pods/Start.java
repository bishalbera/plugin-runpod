package io.kestra.plugin.runpod.pods;

import io.kestra.core.models.annotations.Example;
import io.kestra.core.models.annotations.Plugin;
import io.swagger.v3.oas.annotations.media.Schema;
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
    title = "Start a RunPod Pod",
    description = """
        Requests a start transition for an EXITED or ERROR Pod and returns its updated lifecycle state. This task does not wait for the Pod to become ready or start a workload inside it. The API key must have the pods:write scope.
        """
)
@Plugin(
    examples = {
        @Example(
            title = "Start a Pod and inspect its returned state",
            full = true,
            code = """
                id: runpod_start_pod
                namespace: company.team

                inputs:
                  - id: podId
                    type: STRING

                tasks:
                  - id: start_pod
                    type: io.kestra.plugin.runpod.pods.Start
                    apiKey: "{{ secret('RUNPOD_API_KEY') }}"
                    podId: "{{ inputs.podId }}"
                  - id: log_status
                    type: io.kestra.plugin.core.log.Log
                    message: "Pod {{ outputs.start_pod.id }} returned status {{ outputs.start_pod.status }}"
                """
        )
    }
)
public class Start extends AbstractPodActionTask {
    @Override
    protected String action() {
        return "start";
    }

    @Override
    protected String conflictMessage() {
        return "RunPod could not start Pod (409). Check its current state and account compute limits.";
    }
}
