package io.kestra.plugin.runpod.gpu;

import io.kestra.core.exceptions.IllegalVariableEvaluationException;
import io.kestra.core.exceptions.InvalidTriggerConfigurationException;
import io.kestra.core.http.HttpRequest;
import io.kestra.core.http.HttpResponse;
import io.kestra.core.http.client.HttpClient;
import io.kestra.core.http.client.HttpClientResponseException;
import io.kestra.core.http.client.configurations.HttpConfiguration;
import io.kestra.core.models.annotations.Example;
import io.kestra.core.models.annotations.Plugin;
import io.kestra.core.models.annotations.PluginProperty;
import io.kestra.core.models.conditions.ConditionContext;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.triggers.AbstractTrigger;
import io.kestra.core.models.triggers.PollingTriggerInterface;
import io.kestra.core.models.triggers.StatefulTriggerService;
import io.kestra.core.models.triggers.TriggerContext;
import io.kestra.core.models.triggers.TriggerOutput;
import io.kestra.core.models.triggers.TriggerService;
import io.kestra.core.runners.RunContext;
import io.kestra.core.serializers.JacksonMapper;
import io.kestra.core.storages.kv.KVMetadata;
import io.kestra.core.storages.kv.KVValue;
import io.kestra.core.storages.kv.KVValueAndMetadata;
import io.kestra.plugin.runpod.ResourceId;
import io.kestra.plugin.runpod.RunPodHttp;
import io.kestra.plugin.runpod.models.GpuType;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.ToString;
import lombok.experimental.SuperBuilder;

import java.time.Duration;
import java.time.ZonedDateTime;
import java.util.Optional;
import java.util.Set;

@SuperBuilder
@ToString
@EqualsAndHashCode
@Getter
@NoArgsConstructor
@Schema(
    title = "Trigger when RunPod GPU capacity becomes available",
    description = "Polls one GPU type for current capacity. Fires on the first available check, then only after a confirmed NONE-to-available transition. API failures do not change the saved state. Availability is a snapshot, not a reservation."
)
@Plugin(
    examples = {
        @Example(
            title = "React when an H100 pod can be allocated",
            full = true,
            code = """
                id: runpod_gpu_capacity
                namespace: company.team

                triggers:
                  - id: on_h100_capacity
                    type: io.kestra.plugin.runpod.gpu.CapacityTrigger
                    apiKey: "{{ secret('RUNPOD_API_KEY') }}"
                    gpuType: NVIDIA H100 80GB HBM3
                    product: POD
                    count: 1
                    cloud: SECURE
                    interval: PT5M

                tasks:
                  - id: log_capacity
                    type: io.kestra.plugin.core.log.Log
                    message: "{{ trigger.gpuType }} capacity is {{ trigger.availability }}"
                """
        )
    }
)
public class CapacityTrigger extends AbstractTrigger implements PollingTriggerInterface, TriggerOutput<CapacityTrigger.Output> {
    private static final Set<String> PRODUCTS = Set.of("POD", "CLUSTER", "SERVERLESS");
    private static final Set<String> CLOUDS = Set.of("SECURE", "COMMUNITY");
    private static final Set<String> AVAILABLE_LEVELS = Set.of("LOW", "MEDIUM", "HIGH");
    private static final Duration MIN_INTERVAL = Duration.ofSeconds(30);
    private static final String STATE_PREFIX = "runpod_gpu_capacity_";

    @Schema(title = "RunPod API key", description = "RunPod API key with the catalog:read scope. Provide it through a Kestra secret.")
    @NotNull
    @PluginProperty(secret = true, group = "connection")
    @ToString.Exclude
    private Property<String> apiKey;

    @Schema(title = "RunPod API base URL", description = "HTTPS origin for RunPod resource management requests. Defaults to https://api.runpod.io.")
    @NotNull
    @Builder.Default
    @PluginProperty(group = "connection")
    private Property<String> apiBaseUrl = Property.ofValue(RunPodHttp.CONTROL_PLANE_BASE_URL);

    @Schema(title = "GPU type", description = "GPU type ID from the RunPod catalog, such as NVIDIA H100 80GB HBM3.")
    @NotNull
    @PluginProperty(group = "main")
    private Property<String> gpuType;

    @Schema(title = "Product", description = "Capacity context: POD, CLUSTER, or SERVERLESS. Defaults to POD.")
    @NotNull
    @Builder.Default
    @PluginProperty(group = "main")
    private Property<String> product = Property.ofValue("POD");

    @Schema(title = "GPU count", description = "Number of GPUs needed by the deployment. Defaults to 1.")
    @NotNull
    @Builder.Default
    @PluginProperty(group = "main")
    private Property<Integer> count = Property.ofValue(1);

    @Schema(title = "Cloud", description = "Cloud context: SECURE or COMMUNITY. Defaults to SECURE.")
    @NotNull
    @Builder.Default
    @PluginProperty(group = "main")
    private Property<String> cloud = Property.ofValue("SECURE");

    // Kestra's PollingTriggerInterface requires Duration getInterval() in both supported versions.
    @Schema(title = "Poll interval", description = "Time between capacity checks. Must be at least PT30S; defaults to PT5M.")
    @NotNull
    @Builder.Default
    @PluginProperty(group = "processing")
    private Duration interval = Duration.ofMinutes(5);

    @Override
    public Optional<Execution> evaluate(ConditionContext conditionContext, TriggerContext context) throws Exception {
        validateInterval();
        RunContext runContext = conditionContext.getRunContext();
        String rGpuType = RunPodHttp.requireRendered(runContext, gpuType, String.class, "GPU type");
        String rEncodedGpuType = ResourceId.encodePathSegment(rGpuType, "GPU type");
        String rProduct = RunPodHttp.requireRendered(runContext, product, String.class, "Product");
        int rCount = RunPodHttp.requireRendered(runContext, count, Integer.class, "GPU count");
        String rCloud = RunPodHttp.requireRendered(runContext, cloud, String.class, "Cloud");
        if (!PRODUCTS.contains(rProduct)) {
            throw new IllegalArgumentException("Product must be POD, CLUSTER, or SERVERLESS");
        }
        if (rCount < 1) {
            throw new IllegalArgumentException("GPU count must be at least 1");
        }
        if (!CLOUDS.contains(rCloud)) {
            throw new IllegalArgumentException("Cloud must be SECURE or COMMUNITY");
        }

        String stateKey = STATE_PREFIX + StatefulTriggerService.defaultKey(
            context.getNamespace(), context.getFlowId(), context.getTriggerId());
        CapacityState previous = readState(runContext, context, stateKey);
        String path = "/v2/catalog/gpus/" + rEncodedGpuType + "?include=AVAILABILITY&product=" + rProduct +
            "&count=" + rCount + "&cloud=" + rCloud;
        HttpRequest request = HttpRequest.builder()
            .method("GET")
            .uri(RunPodHttp.uri(runContext, apiBaseUrl, RunPodHttp.CONTROL_PLANE_BASE_URL, path))
            .addHeader("Accept", "application/json")
            .build();

        GpuType gpu;
        try (HttpClient client = newHttpClient(runContext,
            RunPodHttp.configuration(runContext, apiKey, Duration.ofSeconds(30), false))) {
            HttpResponse<GpuType> response;
            try {
                response = RunPodHttp.execute(client, request, GpuType.class);
            } catch (HttpClientResponseException error) {
                if (error.getResponse() != null && error.getResponse().getStatus().getCode() == 404) {
                    throw new HttpClientResponseException("RunPod GPU type not found (404): " + rGpuType, error.getResponse());
                }
                throw error;
            }
            if (response.getStatus().getCode() != 200) {
                throw new IllegalStateException("Unexpected RunPod GPU capacity response status: " + response.getStatus().getCode());
            }
            gpu = response.getBody();
        }
        if (gpu == null || !rGpuType.equals(gpu.getId()) || gpu.getAvailability() == null) {
            throw new IllegalStateException("RunPod GPU capacity response is missing the requested GPU ID or availability");
        }
        String availability = gpu.getAvailability();
        if (!"NONE".equals(availability) && !AVAILABLE_LEVELS.contains(availability)) {
            throw new IllegalStateException("RunPod returned an unknown GPU availability: " + availability);
        }

        boolean available = !"NONE".equals(availability);
        CapacityState current = new CapacityState(rGpuType, rProduct, rCount, rCloud, available);
        if (current.equals(previous)) {
            return Optional.empty();
        }
        if (!available) {
            writeState(runContext, context, stateKey, current);
            return Optional.empty();
        }

        Output output = Output.builder().gpuType(rGpuType).availability(availability)
            .product(rProduct).count(rCount).cloud(rCloud).build();
        Execution execution = TriggerService.generateExecution(this, conditionContext, context, output);
        writeState(runContext, context, stateKey, current);
        runContext.logger().info("RunPod GPU type {} became available ({})", rGpuType, availability);
        return Optional.of(execution);
    }

    @Override
    public ZonedDateTime nextEvaluationDate() throws InvalidTriggerConfigurationException {
        validateInterval();
        return PollingTriggerInterface.super.nextEvaluationDate();
    }

    @Override
    public ZonedDateTime nextEvaluationDate(ConditionContext conditionContext,
                                            Optional<? extends TriggerContext> last) throws InvalidTriggerConfigurationException {
        validateInterval();
        return PollingTriggerInterface.super.nextEvaluationDate(conditionContext, last);
    }

    private void validateInterval() {
        if (interval == null || interval.compareTo(MIN_INTERVAL) < 0) {
            throw new InvalidTriggerConfigurationException("RunPod GPU capacity poll interval must be at least PT30S");
        }
    }

    private CapacityState readState(RunContext runContext, TriggerContext context, String key) throws Exception {
        Optional<KVValue> saved = runContext.namespaceKv(context.getNamespace()).getValue(key);
        if (saved.isEmpty()) {
            return null;
        }
        if (!(saved.get().value() instanceof byte[] bytes)) {
            throw new IllegalStateException("RunPod GPU capacity trigger state has an unexpected format");
        }
        CapacityState state = JacksonMapper.ofJson().readValue(bytes, CapacityState.class);
        if (state == null || state.gpuType() == null || state.product() == null || state.cloud() == null || state.count() < 1) {
            throw new IllegalStateException("RunPod GPU capacity trigger state is incomplete");
        }
        return state;
    }

    private void writeState(RunContext runContext, TriggerContext context, String key, CapacityState state) throws Exception {
        byte[] bytes = JacksonMapper.ofJson().writeValueAsBytes(state);
        runContext.namespaceKv(context.getNamespace()).put(key,
            new KVValueAndMetadata(new KVMetadata("RunPod GPU capacity trigger state", (Duration) null), bytes));
    }

    protected HttpClient newHttpClient(RunContext runContext, HttpConfiguration configuration)
        throws IllegalVariableEvaluationException {
        return new HttpClient(runContext, configuration);
    }

    private record CapacityState(String gpuType, String product, int count, String cloud, boolean available) {
    }

    @Builder
    @Getter
    public static class Output implements io.kestra.core.models.tasks.Output {
        @Schema(title = "GPU type", description = "GPU type ID whose capacity became available.")
        private final String gpuType;

        @Schema(title = "Availability", description = "Current RunPod capacity category: LOW, MEDIUM, or HIGH.")
        private final String availability;

        @Schema(title = "Product", description = "Deployment context used for the capacity check.")
        private final String product;

        @Schema(title = "GPU count", description = "Number of GPUs used for the capacity check.")
        private final Integer count;

        @Schema(title = "Cloud", description = "Cloud context used for the capacity check.")
        private final String cloud;
    }
}
