package io.kestra.plugin.runpod.models;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.kestra.core.models.tasks.Output;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;
import lombok.Value;
import lombok.extern.jackson.Jacksonized;

import java.util.List;

@JsonIgnoreProperties(ignoreUnknown = true)
@Schema(title = "RunPod Pod", description = """
    Selected Pod details returned by RunPod.
    """)
@Value
@Builder
@Jacksonized
public class Pod implements Output {
    @Schema(title = "Pod ID", description = """
        Unique identifier of the Pod.
        """)
    private String id;

    @Schema(title = "Pod name", description = """
        Name of the Pod.
        """)
    private String name;

    @Schema(title = "Pod status", description = """
        Lifecycle status reported by RunPod, such as RUNNING or EXITED.
        """)
    private String status;

    @Schema(title = "Exposed ports", description = """
        Configured Pod ports in port/protocol format.
        """)
    private List<String> ports;

    @Schema(title = "Data center ID", description = """
        Data center selected for the Pod by RunPod.
        """)
    private String dataCenterId;

    @Schema(title = "SSH access", description = """
        Proxy and direct SSH connection details, when available.
        """)
    private Ssh ssh;

    @Schema(title = "Runtime", description = """
        Current Pod runtime and published ports, when available.
        """)
    private PodRuntime runtime;

    @Value
    @Builder
    @Jacksonized
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Ssh {
        @Schema(title = "SSH proxy", description = """
            Connection through RunPod's SSH proxy, when available.
            """)
        private SshConnection proxy;

        @Schema(title = "Direct SSH", description = """
            Direct SSH connection, when a TCP port is published.
            """)
        private SshConnection direct;
    }

    @Value
    @Builder
    @Jacksonized
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class SshConnection {
        @Schema(title = "Host", description = """
            SSH host name or IP address.
            """)
        private String host;

        @Schema(title = "Port", description = """
            SSH port.
            """)
        private Integer port;

        @Schema(title = "Username", description = """
            SSH username.
            """)
        private String username;

        @Schema(title = "Command", description = """
            Suggested SSH command.
            """)
        private String command;
    }

    @Value
    @Builder
    @Jacksonized
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class PodRuntime {
        @Schema(title = "Published ports", description = """
            Port mappings available while the Pod is running.
            """)
        private List<RuntimePort> ports;
    }

    @Value
    @Builder
    @Jacksonized
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class RuntimePort {
        @Schema(title = "Private port", description = """
            Port inside the Pod container.
            """)
        @JsonProperty("private")
        private Integer privatePort;

        @Schema(title = "Public port", description = """
            Externally reachable port.
            """)
        @JsonProperty("public")
        private Integer publicPort;

        @Schema(title = "Protocol", description = """
            Published port protocol.
            """)
        private String type;

        @Schema(title = "IP address", description = """
            Published port IP address.
            """)
        private String ip;
    }
}
