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
    title = "Stop a RunPod Pod",
    description = """
        Stops a running or provisioning Pod, releasing compute while retaining its volume disk. The Pod and attached network volumes are not deleted. The returned Pod reports RunPod's updated lifecycle state. The API key must have the pods:write scope.
        """
)
@Plugin(
    examples = {
        @Example(
            title = "Stop a Pod and inspect its returned state",
            full = true,
            code = """
                id: runpod_stop_pod
                namespace: company.team

                inputs:
                  - id: podId
                    type: STRING

                tasks:
                  - id: stop_pod
                    type: io.kestra.plugin.runpod.pods.Stop
                    apiKey: "{{ secret('RUNPOD_API_KEY') }}"
                    podId: "{{ inputs.podId }}"
                  - id: log_status
                    type: io.kestra.plugin.core.log.Log
                    message: "Pod {{ outputs.stop_pod.id }} returned status {{ outputs.stop_pod.status }}"
                """
        )
    }
)
public class Stop extends AbstractPodActionTask {
    @Override
    protected String action() {
        return "stop";
    }

    @Override
    protected String conflictMessage() {
        return "RunPod could not stop Pod (409). Check its current state and whether it is locked.";
    }
}
