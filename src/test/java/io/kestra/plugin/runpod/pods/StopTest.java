package io.kestra.plugin.runpod.pods;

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
import io.kestra.plugin.runpod.models.Pod;
import jakarta.inject.Inject;
import lombok.NoArgsConstructor;
import lombok.experimental.SuperBuilder;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static com.github.tomakehurst.wiremock.client.WireMock.verify;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@KestraTest
@WireMockTest(httpsEnabled = true)
class StopTest {
    private static final String TEST_API_KEY = "local-test-key";
    private static final String ACTION_URL = "/v2/pods/pod-123/action";

    @Inject
    private RunContextFactory runContextFactory;

    @Test
    void stopsPodAndReturnsItsUpdatedState(WireMockRuntimeInfo wireMockRuntimeInfo) throws Exception {
        stubFor(post(urlEqualTo(ACTION_URL))
            .willReturn(aResponse().withStatus(200)
                .withHeader("Content-Type", "application/json")
                .withBody("{\"id\":\"pod-123\",\"status\":\"EXITED\"}")));

        Pod output = task(wireMockRuntimeInfo, Property.ofExpression("{{ podId }}"))
            .run(runContextFactory.of(Map.of("podId", "pod-123")));

        assertEquals("pod-123", output.getId());
        assertEquals("EXITED", output.getStatus());
        verify(1, postRequestedFor(urlEqualTo(ACTION_URL))
            .withHeader("Authorization", equalTo("Bearer " + TEST_API_KEY))
            .withHeader("Accept", equalTo("application/json"))
            .withHeader("Content-Type", containing("application/json"))
            .withRequestBody(equalToJson("{\"action\":\"stop\"}")));
    }

    @Test
    void explainsConflictingStateOrLock(WireMockRuntimeInfo wireMockRuntimeInfo) {
        stubFor(post(urlEqualTo(ACTION_URL))
            .willReturn(aResponse().withStatus(409)
                .withHeader("Content-Type", "application/problem+json")
                .withBody("{\"title\":\"Conflict\"}")));

        HttpClientResponseException error = assertThrows(HttpClientResponseException.class,
            () -> task(wireMockRuntimeInfo, Property.ofValue("pod-123")).run(runContextFactory.of()));

        assertEquals(409, error.getResponse().getStatus().getCode());
        assertTrue(error.getMessage().contains("current state and whether it is locked"));
    }

    @Test
    void rejectsBodylessSuccessBecauseStopReturnsAnUpdatedPod(WireMockRuntimeInfo wireMockRuntimeInfo) {
        stubFor(post(urlEqualTo(ACTION_URL))
            .willReturn(aResponse().withStatus(204)));

        IllegalStateException error = assertThrows(IllegalStateException.class,
            () -> task(wireMockRuntimeInfo, Property.ofValue("pod-123")).run(runContextFactory.of()));

        assertTrue(error.getMessage().contains("204"));
    }

    @Test
    void rejectsInvalidPodIdBeforeSendingARequest(WireMockRuntimeInfo wireMockRuntimeInfo) {
        assertThrows(IllegalArgumentException.class,
            () -> task(wireMockRuntimeInfo, Property.ofValue(".."))
                .run(runContextFactory.of()));

        verify(0, postRequestedFor(urlPathMatching("/v2/pods/.*/action")));
    }

    private Stop task(WireMockRuntimeInfo wireMockRuntimeInfo, Property<String> podId) {
        return TestStop.builder()
            .id("stop-pod")
            .type(Stop.class.getName())
            .apiKey(Property.ofValue(TEST_API_KEY))
            .apiBaseUrl(Property.ofValue(wireMockRuntimeInfo.getHttpsBaseUrl()))
            .podId(podId)
            .build();
    }

    @SuperBuilder
    @NoArgsConstructor
    public static class TestStop extends Stop {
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
