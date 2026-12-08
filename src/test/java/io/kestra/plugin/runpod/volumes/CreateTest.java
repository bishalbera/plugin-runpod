package io.kestra.plugin.runpod.volumes;

import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;
import com.github.tomakehurst.wiremock.junit5.WireMockTest;
import com.github.tomakehurst.wiremock.http.Fault;
import io.kestra.core.exceptions.IllegalVariableEvaluationException;
import io.kestra.core.http.client.HttpClient;
import io.kestra.core.http.client.HttpClientResponseException;
import io.kestra.core.http.client.configurations.HttpConfiguration;
import io.kestra.core.http.client.configurations.SslOptions;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.property.Property;
import io.kestra.core.runners.RunContext;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.plugin.runpod.models.NetworkVolume;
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
import static com.github.tomakehurst.wiremock.client.WireMock.verify;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@KestraTest
@WireMockTest(httpsEnabled = true)
class CreateTest {
    private static final String TEST_API_KEY = "local-test-key";

    @Inject
    private RunContextFactory runContextFactory;

    @Test
    void createsVolumeWithRenderedPropertiesAndDefaultTier(WireMockRuntimeInfo info) throws Exception {
        stubCreatedVolume();

        Create task = task(info, Property.ofExpression("{{ volumeName }}"),
            Property.ofExpression("{{ volumeSize }}"), Property.ofExpression("{{ dataCenter }}"), null);
        NetworkVolume output = task.run(runContextFactory.of(Map.of(
            "volumeName", "training-dataset", "volumeSize", 50, "dataCenter", "US-KS-2"
        )));

        assertEquals("volume-123", output.getId());
        assertEquals("training-dataset", output.getName());
        assertEquals(50, output.getSize());
        assertEquals("US-KS-2", output.getDataCenter());
        assertEquals("HIGH_PERFORMANCE", output.getType());
        verify(1, postRequestedFor(urlEqualTo("/v2/network-volumes"))
            .withHeader("Authorization", equalTo("Bearer " + TEST_API_KEY))
            .withHeader("Accept", equalTo("application/json"))
            .withHeader("Content-Type", containing("application/json"))
            .withRequestBody(equalToJson("""
                {"name":"training-dataset","size":50,"dataCenter":"US-KS-2"}
                """)));
    }

    @Test
    void sendsOptionalStorageTierWhenConfigured(WireMockRuntimeInfo info) throws Exception {
        stubCreatedVolume();

        Create task = task(info, Property.ofValue("training-dataset"), Property.ofValue(50),
            Property.ofValue("US-KS-2"), Property.ofExpression("{{ tier }}"));
        task.run(runContextFactory.of(Map.of("tier", "STANDARD")));

        verify(1, postRequestedFor(urlEqualTo("/v2/network-volumes"))
            .withRequestBody(equalToJson("""
                {"name":"training-dataset","size":50,"dataCenter":"US-KS-2","type":"STANDARD"}
                """)));
    }

    @Test
    void rejectsInvalidInputsBeforeSendingARequest(WireMockRuntimeInfo info) {
        for (String name : new String[] {"", " "}) {
            assertThrows(IllegalArgumentException.class, () -> task(info, Property.ofValue(name),
                Property.ofValue(50), Property.ofValue("US-KS-2"), null).run(runContextFactory.of()));
        }
        for (int size : new int[] {9, 4097}) {
            assertThrows(IllegalArgumentException.class, () -> task(info, Property.ofValue("training-dataset"),
                Property.ofValue(size), Property.ofValue("US-KS-2"), null).run(runContextFactory.of()));
        }
        assertThrows(IllegalArgumentException.class, () -> task(info, Property.ofValue("training-dataset"),
            Property.ofValue(50), Property.ofValue(" "), null).run(runContextFactory.of()));
        assertThrows(IllegalArgumentException.class, () -> task(info, Property.ofValue("training-dataset"),
            Property.ofValue(50), Property.ofValue("US-KS-2"), Property.ofValue("FAST"))
            .run(runContextFactory.of()));

        verify(0, postRequestedFor(urlEqualTo("/v2/network-volumes")));
    }

    @Test
    void explainsAccountStorageLimitConflictWithoutRetrying(WireMockRuntimeInfo info) {
        stubFor(post(urlEqualTo("/v2/network-volumes"))
            .willReturn(aResponse().withStatus(409).withHeader("Content-Type", "application/problem+json")
                .withBody("{\"title\":\"Conflict\",\"detail\":\"Storage limit exceeded\"}")));

        HttpClientResponseException error = assertThrows(HttpClientResponseException.class,
            () -> task(info).run(runContextFactory.of()));

        assertEquals(409, error.getResponse().getStatus().getCode());
        assertTrue(error.getMessage().contains("network volume limit"));
        verify(1, postRequestedFor(urlEqualTo("/v2/network-volumes")));
    }

    @Test
    void explainsMissingWriteScope(WireMockRuntimeInfo info) {
        stubFor(post(urlEqualTo("/v2/network-volumes"))
            .willReturn(aResponse().withStatus(403).withHeader("Content-Type", "application/problem+json")
                .withBody("{\"title\":\"Forbidden\"}")));

        HttpClientResponseException error = assertThrows(HttpClientResponseException.class,
            () -> task(info).run(runContextFactory.of()));

        assertEquals(403, error.getResponse().getStatus().getCode());
        assertTrue(error.getMessage().contains("volumes:write"));
        verify(1, postRequestedFor(urlEqualTo("/v2/network-volumes")));
    }

    @Test
    void doesNotReplayCreateAfterServerError(WireMockRuntimeInfo info) {
        stubFor(post(urlEqualTo("/v2/network-volumes"))
            .willReturn(aResponse().withStatus(503).withHeader("Content-Type", "application/problem+json")
                .withBody("{\"title\":\"Service Unavailable\"}")));

        HttpClientResponseException error = assertThrows(HttpClientResponseException.class,
            () -> task(info).run(runContextFactory.of()));

        assertEquals(503, error.getResponse().getStatus().getCode());
        assertTrue(error.getMessage().contains("check existing network volumes"));
        verify(1, postRequestedFor(urlEqualTo("/v2/network-volumes")));
    }

    @Test
    void doesNotReplayCreateAfterConnectionReset(WireMockRuntimeInfo info) {
        stubFor(post(urlEqualTo("/v2/network-volumes"))
            .willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));

        assertThrows(Exception.class, () -> task(info).run(runContextFactory.of()));

        verify(1, postRequestedFor(urlEqualTo("/v2/network-volumes")));
    }

    @Test
    void rejectsSuccessfulResponseWithoutId(WireMockRuntimeInfo info) {
        stubFor(post(urlEqualTo("/v2/network-volumes"))
            .willReturn(aResponse().withStatus(201).withHeader("Content-Type", "application/json")
                .withBody("{\"name\":\"training-dataset\",\"size\":50}")));

        IllegalStateException error = assertThrows(IllegalStateException.class,
            () -> task(info).run(runContextFactory.of()));

        assertTrue(error.getMessage().contains("missing id"));
        verify(1, postRequestedFor(urlEqualTo("/v2/network-volumes")));
    }

    @Test
    void rejectsEmptySuccessfulResponse(WireMockRuntimeInfo info) {
        stubFor(post(urlEqualTo("/v2/network-volumes"))
            .willReturn(aResponse().withStatus(201).withHeader("Content-Type", "application/json")));

        IllegalStateException error = assertThrows(IllegalStateException.class,
            () -> task(info).run(runContextFactory.of()));

        assertTrue(error.getMessage().contains("empty network volume create response"));
    }

    private void stubCreatedVolume() {
        stubFor(post(urlEqualTo("/v2/network-volumes"))
            .willReturn(aResponse().withStatus(201).withHeader("Content-Type", "application/json")
                .withBody("""
                    {"id":"volume-123","name":"training-dataset","size":50,
                     "dataCenter":"US-KS-2","type":"HIGH_PERFORMANCE"}
                    """)));
    }

    private Create task(WireMockRuntimeInfo info) {
        return task(info, Property.ofValue("training-dataset"), Property.ofValue(50),
            Property.ofValue("US-KS-2"), null);
    }

    private Create task(WireMockRuntimeInfo info, Property<String> name, Property<Integer> size,
                        Property<String> dataCenter, Property<String> type) {
        return TestCreate.builder()
            .id("create-volume")
            .type(Create.class.getName())
            .apiKey(Property.ofValue(TEST_API_KEY))
            .apiBaseUrl(Property.ofValue(info.getHttpsBaseUrl()))
            .name(name)
            .size(size)
            .dataCenter(dataCenter)
            .volumeType(type)
            .build();
    }

    @SuperBuilder
    @NoArgsConstructor
    public static class TestCreate extends Create {
        @Override
        protected HttpClient newHttpClient(RunContext runContext, HttpConfiguration configuration) throws IllegalVariableEvaluationException {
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
