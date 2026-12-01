package io.kestra.plugin.runpod.pods;

import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;
import com.github.tomakehurst.wiremock.junit5.WireMockTest;
import io.kestra.core.http.client.HttpClientResponseException;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.property.Property;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.plugin.runpod.models.Pod;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.verify;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

@KestraTest
@WireMockTest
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
        verify(1, getRequestedFor(urlEqualTo("/v2/pods/pod-123"))
            .withHeader("Authorization", equalTo("Bearer " + TEST_API_KEY)));
    }

    private Get task(WireMockRuntimeInfo wireMockRuntimeInfo, Property<String> podId) {
        return Get.builder()
            .id("get-pod")
            .type(Get.class.getName())
            .apiKey(Property.ofValue(TEST_API_KEY))
            .apiBaseUrl(Property.ofValue(wireMockRuntimeInfo.getHttpBaseUrl()))
            .podId(podId)
            .build();
    }
}
