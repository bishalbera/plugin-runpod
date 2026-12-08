package io.kestra.plugin.runpod.endpoints;

import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;
import com.github.tomakehurst.wiremock.junit5.WireMockTest;
import io.kestra.core.exceptions.IllegalVariableEvaluationException;
import io.kestra.core.http.client.HttpClient;
import io.kestra.core.http.client.HttpClientResponseException;
import io.kestra.core.http.client.configurations.HttpConfiguration;
import io.kestra.core.http.client.configurations.SslOptions;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.property.Property;
import io.kestra.core.runners.RunContext;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.core.serializers.JacksonMapper;
import io.kestra.plugin.runpod.models.Endpoint;
import jakarta.inject.Inject;
import lombok.NoArgsConstructor;
import lombok.experimental.SuperBuilder;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static com.github.tomakehurst.wiremock.client.WireMock.verify;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@KestraTest
@WireMockTest(httpsEnabled = true)
class GetTest {
    private static final String TEST_API_KEY = "local-test-key";

    @Inject
    private RunContextFactory runContextFactory;

    @Test
    void getsQueueEndpointWithRenderedIdAndBearerAuthentication(WireMockRuntimeInfo info) throws Exception {
        stubFor(get(urlEqualTo("/v2/serverless/ep-123"))
            .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                .withBody("""
                    {"id":"ep-123","name":"inference","type":"QUEUE",
                     "requestUrls":{"run":"https://api.runpod.ai/v2/ep-123/run",
                                    "status":"https://api.runpod.ai/v2/ep-123/status/{job_id}"},
                     "env":{"API_TOKEN":"private-value"},
                     "workers":{"min":0,"max":2},
                     "scaling":{"type":"QUEUE_DELAY","queueDelay":4}}
                    """)));

        Endpoint output = task(info, Property.ofExpression("{{ endpointId }}"))
            .run(runContextFactory.of(Map.of("endpointId", "ep-123")));

        assertEquals("ep-123", output.getId());
        assertEquals("inference", output.getName());
        assertEquals("QUEUE", output.getType());
        assertEquals("https://api.runpod.ai/v2/ep-123/run", output.getRequestUrls().get("run"));
        assertEquals("https://api.runpod.ai/v2/ep-123/status/{job_id}", output.getRequestUrls().get("status"));
        assertFalse(JacksonMapper.ofJson().writeValueAsString(output).contains("private-value"));
        verify(1, getRequestedFor(urlEqualTo("/v2/serverless/ep-123"))
            .withHeader("Authorization", equalTo("Bearer " + TEST_API_KEY))
            .withHeader("Accept", equalTo("application/json")));
    }

    @Test
    void getsLoadBalancingEndpointUrls(WireMockRuntimeInfo info) throws Exception {
        stubFor(get(urlEqualTo("/v2/serverless/ep-123"))
            .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                .withBody("""
                    {"id":"ep-123","name":"http-service","type":"LOAD_BALANCER",
                     "requestUrls":{"base":"https://ep-123.api.runpod.ai",
                                    "health":"https://ep-123.api.runpod.ai/ping"}}
                    """)));

        Endpoint output = task(info, Property.ofValue("ep-123")).run(runContextFactory.of());

        assertEquals("LOAD_BALANCER", output.getType());
        assertEquals("https://ep-123.api.runpod.ai", output.getRequestUrls().get("base"));
        assertFalse(output.getRequestUrls().containsKey("run"));
    }

    @Test
    void encodesEndpointIdAsOnePathSegment(WireMockRuntimeInfo info) throws Exception {
        stubFor(get(urlEqualTo("/v2/serverless/ep%2Fa%20b"))
            .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                .withBody("{\"id\":\"ep/a b\"}")));

        Endpoint output = task(info, Property.ofValue("ep/a b")).run(runContextFactory.of());

        assertEquals("ep/a b", output.getId());
        verify(1, getRequestedFor(urlEqualTo("/v2/serverless/ep%2Fa%20b")));
    }

    @Test
    void explainsMissingEndpoint(WireMockRuntimeInfo info) {
        stubFor(get(urlEqualTo("/v2/serverless/ep-123"))
            .willReturn(aResponse().withStatus(404).withBody("{\"title\":\"Not Found\"}")));

        HttpClientResponseException error = assertThrows(HttpClientResponseException.class,
            () -> task(info, Property.ofValue("ep-123")).run(runContextFactory.of()));

        assertEquals(404, error.getResponse().getStatus().getCode());
        assertTrue(error.getMessage().contains("endpoint not found"));
    }

    @Test
    void explainsMissingReadScope(WireMockRuntimeInfo info) {
        stubFor(get(urlEqualTo("/v2/serverless/ep-123"))
            .willReturn(aResponse().withStatus(403).withBody("{\"title\":\"Forbidden\"}")));

        HttpClientResponseException error = assertThrows(HttpClientResponseException.class,
            () -> task(info, Property.ofValue("ep-123")).run(runContextFactory.of()));

        assertEquals(403, error.getResponse().getStatus().getCode());
        assertTrue(error.getMessage().contains("required scope"));
    }

    @Test
    void rejectsInvalidIdsBeforeSendingARequest(WireMockRuntimeInfo info) {
        for (String endpointId : new String[] {"", " ", ".", ".."}) {
            assertThrows(IllegalArgumentException.class,
                () -> task(info, Property.ofValue(endpointId)).run(runContextFactory.of()));
        }
        verify(0, getRequestedFor(urlPathMatching("/v2/serverless/.*")));
    }

    @Test
    void rejectsEmptyOrIncompleteSuccessResponse(WireMockRuntimeInfo info) {
        stubFor(get(urlEqualTo("/v2/serverless/ep-123"))
            .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                .withBody("{\"name\":\"inference\"}")));

        IllegalStateException missingId = assertThrows(IllegalStateException.class,
            () -> task(info, Property.ofValue("ep-123")).run(runContextFactory.of()));
        assertTrue(missingId.getMessage().contains("missing id"));

        stubFor(get(urlEqualTo("/v2/serverless/ep-123"))
            .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json")));

        IllegalStateException empty = assertThrows(IllegalStateException.class,
            () -> task(info, Property.ofValue("ep-123")).run(runContextFactory.of()));
        assertTrue(empty.getMessage().contains("empty or malformed JSON response"));
    }

    private Get task(WireMockRuntimeInfo info, Property<String> endpointId) {
        return TestGet.builder()
            .id("get-endpoint")
            .type(Get.class.getName())
            .apiKey(Property.ofValue(TEST_API_KEY))
            .apiBaseUrl(Property.ofValue(info.getHttpsBaseUrl()))
            .endpointId(endpointId)
            .build();
    }

    @SuperBuilder
    @NoArgsConstructor
    public static class TestGet extends Get {
        @Override
        protected HttpClient newHttpClient(RunContext runContext, HttpConfiguration configuration) throws IllegalVariableEvaluationException {
            HttpConfiguration testConfiguration = HttpConfiguration.builder()
                .auth(configuration.getAuth())
                .followRedirects(configuration.getFollowRedirects())
                .ssl(SslOptions.builder().insecureTrustAllCertificates(Property.ofValue(true)).build())
                .build();
            return new HttpClient(runContext, testConfiguration);
        }
    }
}
