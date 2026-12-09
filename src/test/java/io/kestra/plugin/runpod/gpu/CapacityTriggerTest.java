package io.kestra.plugin.runpod.gpu;

import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;
import com.github.tomakehurst.wiremock.junit5.WireMockTest;
import io.kestra.core.exceptions.IllegalVariableEvaluationException;
import io.kestra.core.exceptions.InvalidTriggerConfigurationException;
import io.kestra.core.http.client.HttpClient;
import io.kestra.core.http.client.HttpClientResponseException;
import io.kestra.core.http.client.configurations.HttpConfiguration;
import io.kestra.core.http.client.configurations.SslOptions;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.conditions.ConditionContext;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.flows.Flow;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.triggers.TriggerContext;
import io.kestra.core.runners.DefaultRunContext;
import io.kestra.core.runners.RunContext;
import io.kestra.core.runners.RunContextFactory;
import jakarta.inject.Inject;
import lombok.NoArgsConstructor;
import lombok.experimental.SuperBuilder;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static com.github.tomakehurst.wiremock.client.WireMock.verify;
import static com.github.tomakehurst.wiremock.stubbing.Scenario.STARTED;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@KestraTest
@WireMockTest(httpsEnabled = true)
class CapacityTriggerTest {
    private static final String GPU_ID = "NVIDIA H100 80GB HBM3";
    private static final String GPU_PATH = "/v2/catalog/gpus/NVIDIA%20H100%2080GB%20HBM3";
    private static final String DEFAULT_QUERY = "?include=AVAILABILITY&product=POD&count=1&cloud=SECURE";

    @Inject
    private RunContextFactory runContextFactory;

    @Test
    void firstAvailableCheckFiresAndPublishesTypedOutput(WireMockRuntimeInfo info) throws Exception {
        stubGpu("HIGH");
        TestTrigger trigger = trigger(info);
        String flowId = newFlowId();

        Optional<Execution> execution = evaluate(trigger, flowId);

        assertTrue(execution.isPresent());
        assertNotNull(execution.get().getId());
        assertEquals(GPU_ID, execution.get().getTrigger().getVariables().get("gpuType"));
        assertEquals("HIGH", execution.get().getTrigger().getVariables().get("availability"));
        assertEquals("POD", execution.get().getTrigger().getVariables().get("product"));
        assertEquals(1, execution.get().getTrigger().getVariables().get("count"));
        assertEquals("SECURE", execution.get().getTrigger().getVariables().get("cloud"));
        verify(1, getRequestedFor(urlEqualTo(GPU_PATH + DEFAULT_QUERY))
            .withHeader("Authorization", equalTo("Bearer local-test-key"))
            .withHeader("Accept", equalTo("application/json")));
    }

    @Test
    void firesOnlyOnConfirmedUnavailableToAvailableTransitions(WireMockRuntimeInfo info) throws Exception {
        stubFor(get(urlEqualTo(GPU_PATH + DEFAULT_QUERY)).inScenario("capacity-transitions")
            .whenScenarioStateIs(STARTED).willReturn(gpuResponse("NONE")).willSetStateTo("high"));
        stubFor(get(urlEqualTo(GPU_PATH + DEFAULT_QUERY)).inScenario("capacity-transitions")
            .whenScenarioStateIs("high").willReturn(gpuResponse("HIGH")).willSetStateTo("medium"));
        stubFor(get(urlEqualTo(GPU_PATH + DEFAULT_QUERY)).inScenario("capacity-transitions")
            .whenScenarioStateIs("medium").willReturn(gpuResponse("MEDIUM")).willSetStateTo("none-again"));
        stubFor(get(urlEqualTo(GPU_PATH + DEFAULT_QUERY)).inScenario("capacity-transitions")
            .whenScenarioStateIs("none-again").willReturn(gpuResponse("NONE")).willSetStateTo("low"));
        stubFor(get(urlEqualTo(GPU_PATH + DEFAULT_QUERY)).inScenario("capacity-transitions")
            .whenScenarioStateIs("low").willReturn(gpuResponse("LOW")));
        TestTrigger trigger = trigger(info);
        String flowId = newFlowId();

        assertFalse(evaluate(trigger, flowId).isPresent());
        assertTrue(evaluate(trigger, flowId).isPresent());
        assertFalse(evaluate(trigger, flowId).isPresent());
        assertFalse(evaluate(trigger, flowId).isPresent());
        assertTrue(evaluate(trigger, flowId).isPresent());

        verify(5, getRequestedFor(urlEqualTo(GPU_PATH + DEFAULT_QUERY)));
    }

    @Test
    void restartReadsPersistedStateAndDoesNotRepeatAvailability(WireMockRuntimeInfo info) throws Exception {
        stubGpu("HIGH");
        String flowId = newFlowId();

        assertTrue(evaluate(trigger(info), flowId).isPresent());
        assertFalse(evaluate(trigger(info), flowId).isPresent());

        verify(2, getRequestedFor(urlEqualTo(GPU_PATH + DEFAULT_QUERY)));
    }

    @Test
    void apiErrorDoesNotRearmOrFire(WireMockRuntimeInfo info) throws Exception {
        stubGpu("HIGH");
        TestTrigger trigger = trigger(info);
        String flowId = newFlowId();
        assertTrue(evaluate(trigger, flowId).isPresent());

        stubFor(get(urlEqualTo(GPU_PATH + DEFAULT_QUERY))
            .willReturn(aResponse().withStatus(403).withHeader("Content-Type", "application/problem+json")
                .withBody("{\"title\":\"Forbidden\"}")));
        HttpClientResponseException error = assertThrows(HttpClientResponseException.class,
            () -> evaluate(trigger, flowId));
        assertEquals(403, error.getResponse().getStatus().getCode());

        stubGpu("HIGH");
        assertFalse(evaluate(trigger, flowId).isPresent());
    }

    @Test
    void temporaryServerErrorPreservesAvailabilityState(WireMockRuntimeInfo info) throws Exception {
        stubGpu("MEDIUM");
        TestTrigger trigger = trigger(info);
        String flowId = newFlowId();
        assertTrue(evaluate(trigger, flowId).isPresent());

        stubFor(get(urlEqualTo(GPU_PATH + DEFAULT_QUERY))
            .willReturn(aResponse().withStatus(503).withHeader("Content-Type", "application/problem+json")
                .withBody("{\"title\":\"Service Unavailable\"}")));
        HttpClientResponseException error = assertThrows(HttpClientResponseException.class,
            () -> evaluate(trigger, flowId));
        assertEquals(503, error.getResponse().getStatus().getCode());

        stubGpu("HIGH");
        assertFalse(evaluate(trigger, flowId).isPresent());
    }

    @Test
    void missingGpuTypeIsAnErrorNotUnavailable(WireMockRuntimeInfo info) {
        stubFor(get(urlEqualTo(GPU_PATH + DEFAULT_QUERY))
            .willReturn(aResponse().withStatus(404).withHeader("Content-Type", "application/problem+json")
                .withBody("{\"title\":\"Not Found\"}")));
        TestTrigger trigger = trigger(info);
        String flowId = newFlowId();

        HttpClientResponseException error = assertThrows(HttpClientResponseException.class,
            () -> evaluate(trigger, flowId));

        assertEquals(404, error.getResponse().getStatus().getCode());
        assertTrue(error.getMessage().contains("GPU type not found"));
    }

    @Test
    void missingOrUnknownAvailabilityDoesNotChangeState(WireMockRuntimeInfo info) throws Exception {
        stubFor(get(urlEqualTo(GPU_PATH + DEFAULT_QUERY)).willReturn(aResponse().withStatus(200)
            .withHeader("Content-Type", "application/json")
            .withBody("{\"id\":\"" + GPU_ID + "\"}")));
        TestTrigger trigger = trigger(info);
        String flowId = newFlowId();

        assertThrows(IllegalStateException.class, () -> evaluate(trigger, flowId));
        stubFor(get(urlEqualTo(GPU_PATH + DEFAULT_QUERY)).willReturn(gpuResponse("UNKNOWN")));
        assertThrows(IllegalStateException.class, () -> evaluate(trigger, flowId));
        stubGpu("HIGH");
        assertTrue(evaluate(trigger, flowId).isPresent());
    }

    @Test
    void changedConfigurationStartsWithNewBaseline(WireMockRuntimeInfo info) throws Exception {
        stubGpu("LOW");
        String flowId = newFlowId();
        assertTrue(evaluate(trigger(info), flowId).isPresent());

        String twoGpuQuery = "?include=AVAILABILITY&product=POD&count=2&cloud=COMMUNITY";
        stubFor(get(urlEqualTo(GPU_PATH + twoGpuQuery)).willReturn(gpuResponse("LOW")));
        TestTrigger changed = TestTrigger.builder().id("capacity").type(CapacityTrigger.class.getName())
            .apiKey(Property.ofValue("local-test-key"))
            .apiBaseUrl(Property.ofValue(info.getHttpsBaseUrl()))
            .gpuType(Property.ofExpression("{{ vars.gpuType }}"))
            .product(Property.ofValue("POD"))
            .count(Property.ofValue(2))
            .cloud(Property.ofValue("COMMUNITY"))
            .build();

        assertTrue(evaluate(changed, flowId).isPresent());
        verify(1, getRequestedFor(urlEqualTo(GPU_PATH + twoGpuQuery)));
    }

    @Test
    void rejectsInvalidInputsAndTooFrequentPollingBeforeRequest(WireMockRuntimeInfo info) {
        TestTrigger invalidInterval = TestTrigger.builder().id("capacity").type(CapacityTrigger.class.getName())
            .apiKey(Property.ofValue("local-test-key"))
            .apiBaseUrl(Property.ofValue(info.getHttpsBaseUrl()))
            .gpuType(Property.ofValue(GPU_ID))
            .interval(Duration.ofSeconds(5))
            .build();
        assertThrows(InvalidTriggerConfigurationException.class, invalidInterval::nextEvaluationDate);
        assertThrows(InvalidTriggerConfigurationException.class,
            () -> evaluate(invalidInterval, newFlowId()));

        TestTrigger invalidCount = TestTrigger.builder().id("capacity").type(CapacityTrigger.class.getName())
            .apiKey(Property.ofValue("local-test-key"))
            .apiBaseUrl(Property.ofValue(info.getHttpsBaseUrl()))
            .gpuType(Property.ofValue(GPU_ID))
            .count(Property.ofValue(0))
            .build();
        assertThrows(IllegalArgumentException.class, () -> evaluate(invalidCount, newFlowId()));
        verify(0, getRequestedFor(urlPathMatching("/v2/catalog/gpus/.*")));
    }

    private Optional<Execution> evaluate(TestTrigger trigger, String flowId) throws Exception {
        Flow flow = Flow.builder().id(flowId).namespace("company.team").tenantId("main")
            .revision(1).variables(Map.of("gpuType", GPU_ID)).tasks(List.of()).build();
        TriggerContext triggerContext = TriggerContext.builder().tenantId("main")
            .namespace("company.team").flowId(flowId).triggerId(trigger.getId())
            .date(ZonedDateTime.now()).build();
        RunContext runContext = runContextFactory.initializer().forScheduler(
            (DefaultRunContext) runContextFactory.of(flow, trigger), triggerContext, trigger);
        ConditionContext conditionContext = ConditionContext.builder().flow(flow).runContext(runContext).build();
        return trigger.evaluate(conditionContext, triggerContext);
    }

    private TestTrigger trigger(WireMockRuntimeInfo info) {
        return TestTrigger.builder().id("capacity").type(CapacityTrigger.class.getName())
            .apiKey(Property.ofValue("local-test-key"))
            .apiBaseUrl(Property.ofValue(info.getHttpsBaseUrl()))
            .gpuType(Property.ofExpression("{{ vars.gpuType }}"))
            .build();
    }

    private static String newFlowId() {
        return "capacity-" + UUID.randomUUID();
    }

    private static void stubGpu(String availability) {
        stubFor(get(urlEqualTo(GPU_PATH + DEFAULT_QUERY)).willReturn(gpuResponse(availability)));
    }

    private static com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder gpuResponse(String availability) {
        return aResponse().withStatus(200).withHeader("Content-Type", "application/json")
            .withBody("{\"id\":\"" + GPU_ID + "\",\"availability\":\"" + availability + "\"}");
    }

    @SuperBuilder
    @NoArgsConstructor
    public static class TestTrigger extends CapacityTrigger {
        @Override
        protected HttpClient newHttpClient(RunContext runContext, HttpConfiguration configuration)
            throws IllegalVariableEvaluationException {
            HttpConfiguration testConfiguration = HttpConfiguration.builder()
                .auth(configuration.getAuth())
                .followRedirects(configuration.getFollowRedirects())
                .allowFailed(configuration.getAllowFailed())
                .timeout(configuration.getTimeout())
                .ssl(SslOptions.builder().insecureTrustAllCertificates(Property.ofValue(true)).build())
                .build();
            return new HttpClient(runContext, testConfiguration);
        }
    }
}
