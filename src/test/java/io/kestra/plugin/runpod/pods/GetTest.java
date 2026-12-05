package io.kestra.plugin.runpod.pods;

import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;
import com.github.tomakehurst.wiremock.junit5.WireMockTest;
import io.kestra.core.http.client.HttpClientResponseException;
import io.kestra.core.http.client.HttpClient;
import io.kestra.core.http.client.configurations.HttpConfiguration;
import io.kestra.core.http.client.configurations.SslOptions;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.property.Property;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.plugin.runpod.models.Pod;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;
import lombok.experimental.SuperBuilder;
import lombok.NoArgsConstructor;
import io.kestra.core.runners.RunContext;
import io.kestra.core.exceptions.IllegalVariableEvaluationException;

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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@KestraTest
@WireMockTest(httpsEnabled = true)
class GetTest {
    private static final String TEST_API_KEY = "local-test-key";

    @Inject
    private RunContextFactory runContextFactory;

    @Test
    void getsPodWithRenderedIdAndBearerAuthentication(WireMockRuntimeInfo wireMockRuntimeInfo) throws Exception {
        stubFor(get(urlEqualTo("/v2/pods/pod-123"))
            .willReturn(aResponse()
                .withStatus(200)
                .withHeader("Content-Type", "application/json")
                .withBody("""
                    {"id":"pod-123","name":"training","status":"RUNNING",
                     "env":{"TOKEN":"must-not-appear-in-output"},
                     "gpu":{"id":"NVIDIA RTX 4090","count":1}}
                    """)));

        Get task = task(wireMockRuntimeInfo, Property.ofExpression("{{ podId }}"));
        Pod output = task.run(runContextFactory.of(Map.of("podId", "pod-123")));

        assertEquals("pod-123", output.getId());
        assertEquals("training", output.getName());
        assertEquals("RUNNING", output.getStatus());
        verify(1, getRequestedFor(urlEqualTo("/v2/pods/pod-123"))
            .withHeader("Authorization", equalTo("Bearer " + TEST_API_KEY))
            .withHeader("Accept", equalTo("application/json")));
    }

    @Test
    void encodesPodIdAsOnePathSegment(WireMockRuntimeInfo wireMockRuntimeInfo) throws Exception {
        stubFor(get(urlEqualTo("/v2/pods/pod%2Fa%20b"))
            .willReturn(aResponse().withStatus(200)
                .withHeader("Content-Type", "application/json")
                .withBody("{\"id\":\"pod/a b\"}")));

        Pod output = task(wireMockRuntimeInfo, Property.ofValue("pod/a b")).run(runContextFactory.of());

        assertEquals("pod/a b", output.getId());
        verify(1, getRequestedFor(urlEqualTo("/v2/pods/pod%2Fa%20b")));
    }

    @Test
    void rejectsForbiddenResponse(WireMockRuntimeInfo wireMockRuntimeInfo) {
        stubFor(get(urlEqualTo("/v2/pods/pod-123"))
            .willReturn(aResponse()
                .withStatus(403)
                .withHeader("Content-Type", "application/json")
                .withBody("{\"message\":\"Forbidden\"}")));

        Get task = task(wireMockRuntimeInfo, Property.ofValue("pod-123"));

        HttpClientResponseException error = assertThrows(HttpClientResponseException.class,
            () -> task.run(runContextFactory.of(Map.of())));
        assertEquals(403, error.getResponse().getStatus().getCode());
        assertTrue(error.getMessage().contains("API key's required scope"));
        verify(1, getRequestedFor(urlEqualTo("/v2/pods/pod-123"))
            .withHeader("Authorization", equalTo("Bearer " + TEST_API_KEY)));
    }

    @Test
    void explainsUnauthorizedResponse(WireMockRuntimeInfo wireMockRuntimeInfo) {
        stubFor(get(urlEqualTo("/v2/pods/pod-123"))
            .willReturn(aResponse().withStatus(401).withBody("{\"message\":\"Unauthorized\"}")));

        HttpClientResponseException error = assertThrows(HttpClientResponseException.class,
            () -> task(wireMockRuntimeInfo, Property.ofValue("pod-123")).run(runContextFactory.of()));

        assertEquals(401, error.getResponse().getStatus().getCode());
        assertTrue(error.getMessage().contains("Check the API key"));
    }

    @Test
    void explainsMissingPod(WireMockRuntimeInfo wireMockRuntimeInfo) {
        stubFor(get(urlEqualTo("/v2/pods/pod-123"))
            .willReturn(aResponse().withStatus(404).withBody("{\"message\":\"Not found\"}")));

        HttpClientResponseException error = assertThrows(HttpClientResponseException.class,
            () -> task(wireMockRuntimeInfo, Property.ofValue("pod-123")).run(runContextFactory.of()));

        assertEquals(404, error.getResponse().getStatus().getCode());
        assertTrue(error.getMessage().contains("Pod not found"));
    }

    @Test
    void rejectsBlankAndDotPodIdsBeforeSendingARequest(WireMockRuntimeInfo wireMockRuntimeInfo) {
        for (String podId : new String[] {"", " ", ".", ".."}) {
            assertThrows(IllegalArgumentException.class,
                () -> task(wireMockRuntimeInfo, Property.ofValue(podId)).run(runContextFactory.of()));
        }
        verify(0, getRequestedFor(urlPathMatching("/v2/pods/.*")));
    }

    @Test
    void rejectsPlainHttpBeforeSendingARequest(WireMockRuntimeInfo wireMockRuntimeInfo) {
        Get task = TestGet.builder()
            .id("get-pod")
            .type(Get.class.getName())
            .apiKey(Property.ofValue(TEST_API_KEY))
            .apiBaseUrl(Property.ofValue(wireMockRuntimeInfo.getHttpBaseUrl()))
            .podId(Property.ofValue("pod-123"))
            .build();

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
            () -> task.run(runContextFactory.of()));

        assertTrue(error.getMessage().contains("HTTPS origin"));
        verify(0, getRequestedFor(urlEqualTo("/v2/pods/pod-123")));
    }

    @Test
    void rejectsEmptyPodResponse(WireMockRuntimeInfo wireMockRuntimeInfo) {
        stubFor(get(urlEqualTo("/v2/pods/pod-123"))
            .willReturn(aResponse().withStatus(200)));

        IllegalStateException error = assertThrows(IllegalStateException.class,
            () -> task(wireMockRuntimeInfo, Property.ofValue("pod-123")).run(runContextFactory.of()));

        assertTrue(error.getMessage().contains("empty or malformed JSON response"));
    }

    @Test
    void namesMissingIdInPodResponse(WireMockRuntimeInfo wireMockRuntimeInfo) {
        stubFor(get(urlEqualTo("/v2/pods/pod-123"))
            .willReturn(aResponse().withStatus(200)
                .withHeader("Content-Type", "application/json")
                .withBody("{\"name\":\"training\",\"status\":\"RUNNING\"}")));

        IllegalStateException error = assertThrows(IllegalStateException.class,
            () -> task(wireMockRuntimeInfo, Property.ofValue("pod-123")).run(runContextFactory.of()));

        assertTrue(error.getMessage().contains("missing id"));
    }

    @Test
    void acceptsPodWithoutOptionalNameAndStatus(WireMockRuntimeInfo wireMockRuntimeInfo) throws Exception {
        stubFor(get(urlEqualTo("/v2/pods/pod-123"))
            .willReturn(aResponse().withStatus(200)
                .withHeader("Content-Type", "application/json")
                .withBody("{\"id\":\"pod-123\"}")));

        Pod output = task(wireMockRuntimeInfo, Property.ofValue("pod-123")).run(runContextFactory.of());

        assertEquals("pod-123", output.getId());
        assertNull(output.getName());
        assertNull(output.getStatus());
    }

    private Get task(WireMockRuntimeInfo wireMockRuntimeInfo, Property<String> podId) {
        return TestGet.builder()
            .id("get-pod")
            .type(Get.class.getName())
            .apiKey(Property.ofValue(TEST_API_KEY))
            .apiBaseUrl(Property.ofValue(wireMockRuntimeInfo.getHttpsBaseUrl()))
            .podId(podId)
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
