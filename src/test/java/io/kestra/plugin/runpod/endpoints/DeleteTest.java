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
    void deletesEndpointWithRenderedIdAndBearerAuthentication(WireMockRuntimeInfo info) throws Exception {
        stubFor(delete(urlEqualTo("/v2/serverless/ep-123"))
            .willReturn(aResponse().withStatus(204)));

        Delete task = task(info, Property.ofExpression("{{ endpointId }}"));
        assertNull(task.run(runContextFactory.of(Map.of("endpointId", "ep-123"))));

        verify(1, deleteRequestedFor(urlEqualTo("/v2/serverless/ep-123"))
            .withHeader("Authorization", equalTo("Bearer " + TEST_API_KEY))
            .withHeader("Accept", equalTo("application/json")));
    }

    @Test
    void encodesEndpointIdAsOnePathSegment(WireMockRuntimeInfo info) throws Exception {
        stubFor(delete(urlEqualTo("/v2/serverless/ep%2Fwith%20space"))
            .willReturn(aResponse().withStatus(204)));

        assertNull(task(info, Property.ofValue("ep/with space")).run(runContextFactory.of()));

        verify(1, deleteRequestedFor(urlEqualTo("/v2/serverless/ep%2Fwith%20space")));
    }

    @Test
    void reportsMissingEndpointAsError(WireMockRuntimeInfo info) {
        stubFor(delete(urlEqualTo("/v2/serverless/ep-123"))
            .willReturn(aResponse().withStatus(404)
                .withHeader("Content-Type", "application/problem+json")
                .withBody("{\"title\":\"Not Found\"}")));

        HttpClientResponseException error = assertThrows(HttpClientResponseException.class,
            () -> task(info, Property.ofValue("ep-123")).run(runContextFactory.of()));

        assertEquals(404, error.getResponse().getStatus().getCode());
        assertTrue(error.getMessage().contains("endpoint not found"));
        verify(1, deleteRequestedFor(urlEqualTo("/v2/serverless/ep-123")));
    }

    @Test
    void reportsMissingWriteScope(WireMockRuntimeInfo info) {
        stubFor(delete(urlEqualTo("/v2/serverless/ep-123"))
            .willReturn(aResponse().withStatus(403)
                .withHeader("Content-Type", "application/problem+json")
                .withBody("{\"title\":\"Forbidden\"}")));

        HttpClientResponseException error = assertThrows(HttpClientResponseException.class,
            () -> task(info, Property.ofValue("ep-123")).run(runContextFactory.of()));

        assertEquals(403, error.getResponse().getStatus().getCode());
        assertTrue(error.getMessage().contains("required scope"));
        verify(1, deleteRequestedFor(urlEqualTo("/v2/serverless/ep-123")));
    }

    @Test
    void rejectsInvalidIdsBeforeSendingARequest(WireMockRuntimeInfo info) {
        for (String endpointId : new String[] {"", " ", ".", ".."}) {
            assertThrows(IllegalArgumentException.class,
                () -> task(info, Property.ofValue(endpointId)).run(runContextFactory.of()));
        }

        verify(0, deleteRequestedFor(urlPathMatching("/v2/serverless/.*")));
    }

    @Test
    void rejectsPlainHttpBeforeSendingCredentials(WireMockRuntimeInfo info) {
        Delete task = TestDelete.builder()
            .id("delete-endpoint")
            .type(Delete.class.getName())
            .apiKey(Property.ofValue(TEST_API_KEY))
            .apiBaseUrl(Property.ofValue(info.getHttpBaseUrl()))
            .endpointId(Property.ofValue("ep-123"))
            .build();

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
            () -> task.run(runContextFactory.of()));

        assertTrue(error.getMessage().contains("HTTPS origin"));
        verify(0, deleteRequestedFor(urlEqualTo("/v2/serverless/ep-123")));
    }

    @Test
    void rejectsUndocumentedSuccessStatus(WireMockRuntimeInfo info) {
        stubFor(delete(urlEqualTo("/v2/serverless/ep-123"))
            .willReturn(aResponse().withStatus(200).withBody("{}")));

        IllegalStateException error = assertThrows(IllegalStateException.class,
            () -> task(info, Property.ofValue("ep-123")).run(runContextFactory.of()));

        assertTrue(error.getMessage().contains("200"));
    }

    private Delete task(WireMockRuntimeInfo info, Property<String> endpointId) {
        return TestDelete.builder()
            .id("delete-endpoint")
            .type(Delete.class.getName())
            .apiKey(Property.ofValue(TEST_API_KEY))
            .apiBaseUrl(Property.ofValue(info.getHttpsBaseUrl()))
            .endpointId(endpointId)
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
