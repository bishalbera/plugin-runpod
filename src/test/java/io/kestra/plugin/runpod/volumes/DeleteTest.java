package io.kestra.plugin.runpod.volumes;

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
import jakarta.inject.Inject;
import lombok.NoArgsConstructor;
import lombok.experimental.SuperBuilder;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.delete;
import static com.github.tomakehurst.wiremock.client.WireMock.deleteRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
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
class DeleteTest {
    private static final String TEST_API_KEY = "local-test-key";

    @Inject
    private RunContextFactory runContextFactory;

    @Test
    void deletesVolumeWithRenderedIdAndBearerAuthentication(WireMockRuntimeInfo wireMockRuntimeInfo) throws Exception {
        stubFor(delete(urlEqualTo("/v2/network-volumes/volume-123"))
            .willReturn(aResponse().withStatus(204)));

        Delete task = task(wireMockRuntimeInfo, Property.ofExpression("{{ volumeId }}"));
        assertNull(task.run(runContextFactory.of(Map.of("volumeId", "volume-123"))));

        verify(1, deleteRequestedFor(urlEqualTo("/v2/network-volumes/volume-123"))
            .withHeader("Authorization", equalTo("Bearer " + TEST_API_KEY))
            .withHeader("Accept", equalTo("application/json")));
    }

    @Test
    void encodesVolumeIdAsOnePathSegment(WireMockRuntimeInfo wireMockRuntimeInfo) throws Exception {
        stubFor(delete(urlEqualTo("/v2/network-volumes/volume%2Fwith%20space"))
            .willReturn(aResponse().withStatus(204)));

        assertNull(task(wireMockRuntimeInfo, Property.ofValue("volume/with space")).run(runContextFactory.of()));

        verify(1, deleteRequestedFor(urlEqualTo("/v2/network-volumes/volume%2Fwith%20space")));
    }

    @Test
    void reportsMissingVolume(WireMockRuntimeInfo wireMockRuntimeInfo) {
        stubFor(delete(urlEqualTo("/v2/network-volumes/volume-123"))
            .willReturn(aResponse().withStatus(404)
                .withHeader("Content-Type", "application/problem+json")
                .withBody("{\"title\":\"Not Found\"}")));

        HttpClientResponseException error = assertThrows(HttpClientResponseException.class,
            () -> task(wireMockRuntimeInfo, Property.ofValue("volume-123")).run(runContextFactory.of()));

        assertEquals(404, error.getResponse().getStatus().getCode());
        assertTrue(error.getMessage().contains("network volume not found"));
    }

    @Test
    void explainsFiveMinuteDeletionConflictWithoutRetrying(WireMockRuntimeInfo wireMockRuntimeInfo) {
        stubFor(delete(urlEqualTo("/v2/network-volumes/volume-123"))
            .willReturn(aResponse().withStatus(409)
                .withHeader("Content-Type", "application/problem+json")
                .withBody("{\"title\":\"Conflict\",\"detail\":\"Retry after 120 seconds\"}")));

        HttpClientResponseException error = assertThrows(HttpClientResponseException.class,
            () -> task(wireMockRuntimeInfo, Property.ofValue("volume-123")).run(runContextFactory.of()));

        assertEquals(409, error.getResponse().getStatus().getCode());
        assertTrue(error.getMessage().contains("five minutes"));
        verify(1, deleteRequestedFor(urlEqualTo("/v2/network-volumes/volume-123")));
    }

    @Test
    void rejectsInvalidVolumeIdsBeforeSendingARequest(WireMockRuntimeInfo wireMockRuntimeInfo) {
        for (String volumeId : new String[] {"", " ", ".", ".."}) {
            assertThrows(IllegalArgumentException.class,
                () -> task(wireMockRuntimeInfo, Property.ofValue(volumeId)).run(runContextFactory.of()));
        }

        verify(0, deleteRequestedFor(urlPathMatching("/v2/network-volumes/.*")));
    }

    @Test
    void rejectsUndocumentedSuccessStatus(WireMockRuntimeInfo wireMockRuntimeInfo) {
        stubFor(delete(urlEqualTo("/v2/network-volumes/volume-123"))
            .willReturn(aResponse().withStatus(200).withBody("{}")));

        IllegalStateException error = assertThrows(IllegalStateException.class,
            () -> task(wireMockRuntimeInfo, Property.ofValue("volume-123")).run(runContextFactory.of()));

        assertTrue(error.getMessage().contains("200"));
    }

    private Delete task(WireMockRuntimeInfo wireMockRuntimeInfo, Property<String> volumeId) {
        return TestDelete.builder()
            .id("delete-volume")
            .type(Delete.class.getName())
            .apiKey(Property.ofValue(TEST_API_KEY))
            .apiBaseUrl(Property.ofValue(wireMockRuntimeInfo.getHttpsBaseUrl()))
            .volumeId(volumeId)
            .build();
    }

    @SuperBuilder
    @NoArgsConstructor
    public static class TestDelete extends Delete {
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
