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
import io.kestra.core.models.tasks.common.FetchType;
import io.kestra.core.runners.RunContext;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.core.serializers.FileSerde;
import jakarta.inject.Inject;
import lombok.NoArgsConstructor;
import lombok.experimental.SuperBuilder;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.util.Map;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.verify;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@KestraTest
@WireMockTest(httpsEnabled = true)
class ListTest {
    @Inject
    private RunContextFactory runContextFactory;

    @Test
    void fetchesAllPagesWithRenderedPageSizeAndEncodedCursor(WireMockRuntimeInfo info) throws Exception {
        stubJson("/v2/serverless?limit=1", """
            {"endpoints":[{"id":"ep-1","name":"queue","type":"QUEUE",
                           "requestUrls":{"run":"https://api.runpod.ai/v2/ep-1/run"}}],
             "pagination":{"nextCursor":"next+one","hasNextPage":true}}
            """);
        stubJson("/v2/serverless?limit=1&cursor=next%2Bone", """
            {"endpoints":[{"id":"ep-2","name":"web","type":"LOAD_BALANCER",
                           "requestUrls":{"base":"https://ep-2.api.runpod.ai"}}],
             "pagination":{"nextCursor":null,"hasNextPage":false}}
            """);

        List.Output output = task(info, Property.ofExpression("{{ pageSize }}"), FetchType.FETCH)
            .run(runContextFactory.of(Map.of("pageSize", 1)));

        assertEquals(2L, output.getSize());
        assertEquals(2, output.getRows().size());
        assertEquals("ep-1", output.getRows().get(0).getId());
        assertEquals("https://api.runpod.ai/v2/ep-1/run", output.getRows().get(0).getRequestUrls().get("run"));
        assertEquals("LOAD_BALANCER", output.getRows().get(1).getType());
        assertNull(output.getRow());
        assertNull(output.getUri());
        verify(1, getRequestedFor(urlEqualTo("/v2/serverless?limit=1"))
            .withHeader("Authorization", equalTo("Bearer local-test-key"))
            .withHeader("Accept", equalTo("application/json")));
        verify(1, getRequestedFor(urlEqualTo("/v2/serverless?limit=1&cursor=next%2Bone")));
        verify(2, getRequestedFor(urlPathEqualTo("/v2/serverless")));
    }

    @Test
    void fetchOneSkipsEmptyPageAndStopsAtFirstEndpoint(WireMockRuntimeInfo info) throws Exception {
        stubJson("/v2/serverless?limit=100", """
            {"endpoints":[],"pagination":{"nextCursor":"next","hasNextPage":true}}
            """);
        stubJson("/v2/serverless?limit=100&cursor=next", """
            {"endpoints":[{"id":"ep-2"}],
             "pagination":{"nextCursor":"later","hasNextPage":true}}
            """);

        List.Output output = task(info, FetchType.FETCH_ONE).run(runContextFactory.of());

        assertEquals("ep-2", output.getRow().getId());
        assertEquals(1L, output.getSize());
        assertNull(output.getRows());
        assertNull(output.getUri());
        verify(2, getRequestedFor(urlPathEqualTo("/v2/serverless")));
    }

    @Test
    void storeWritesSelectedEndpointFieldsWithoutEnvironmentSecrets(WireMockRuntimeInfo info) throws Exception {
        stubJson("/v2/serverless?limit=100", """
            {"endpoints":[{"id":"ep-1","type":"QUEUE","env":{"TOKEN":"must-not-store"}}],
             "pagination":{"nextCursor":"next","hasNextPage":true}}
            """);
        stubJson("/v2/serverless?limit=100&cursor=next", """
            {"endpoints":[{"id":"ep-2","type":"LOAD_BALANCER"}],
             "pagination":{"nextCursor":null,"hasNextPage":false}}
            """);

        RunContext runContext = runContextFactory.of();
        List.Output output = task(info, FetchType.STORE).run(runContext);

        assertEquals(2L, output.getSize());
        assertNull(output.getRows());
        assertNull(output.getRow());
        assertNotNull(output.getUri());
        try (InputStream input = runContext.storage().getFile(output.getUri())) {
            java.util.List<Object> stored = FileSerde.readAll(input).collectList().block();
            assertNotNull(stored);
            assertEquals(2, stored.size());
            assertEquals("ep-1", ((Map<?, ?>) stored.get(0)).get("id"));
            assertFalse(((Map<?, ?>) stored.get(0)).containsKey("env"));
            assertEquals("ep-2", ((Map<?, ?>) stored.get(1)).get("id"));
        }
    }

    @Test
    void noneCountsAllPagesWithoutReturningEndpoints(WireMockRuntimeInfo info) throws Exception {
        stubJson("/v2/serverless?limit=100", """
            {"endpoints":[{"id":"ep-1"}],
             "pagination":{"nextCursor":"next","hasNextPage":true}}
            """);
        stubJson("/v2/serverless?limit=100&cursor=next", """
            {"endpoints":[{"id":"ep-2"}],
             "pagination":{"nextCursor":null,"hasNextPage":false}}
            """);

        List.Output output = task(info, FetchType.NONE).run(runContextFactory.of());

        assertEquals(2L, output.getSize());
        assertNull(output.getRows());
        assertNull(output.getRow());
        assertNull(output.getUri());
        verify(2, getRequestedFor(urlPathEqualTo("/v2/serverless")));
    }

    @Test
    void rejectsMissingNextCursor(WireMockRuntimeInfo info) {
        stubJson("/v2/serverless?limit=100", """
            {"endpoints":[],"pagination":{"nextCursor":null,"hasNextPage":true}}
            """);

        IllegalStateException error = assertThrows(IllegalStateException.class,
            () -> task(info, FetchType.FETCH).run(runContextFactory.of()));

        assertTrue(error.getMessage().contains("next cursor"));
    }

    @Test
    void rejectsRepeatedCursor(WireMockRuntimeInfo info) {
        stubJson("/v2/serverless?limit=100", """
            {"endpoints":[],"pagination":{"nextCursor":"same","hasNextPage":true}}
            """);
        stubJson("/v2/serverless?limit=100&cursor=same", """
            {"endpoints":[],"pagination":{"nextCursor":"same","hasNextPage":true}}
            """);

        IllegalStateException error = assertThrows(IllegalStateException.class,
            () -> task(info, FetchType.FETCH).run(runContextFactory.of()));

        assertTrue(error.getMessage().contains("repeated"));
        verify(2, getRequestedFor(urlPathEqualTo("/v2/serverless")));
    }

    @Test
    void rejectsIncompletePage(WireMockRuntimeInfo info) {
        stubJson("/v2/serverless?limit=100", """
            {"endpoints":[{"id":"ep-1"}],"pagination":{}}
            """);

        IllegalStateException error = assertThrows(IllegalStateException.class,
            () -> task(info, FetchType.FETCH).run(runContextFactory.of()));

        assertTrue(error.getMessage().contains("hasNextPage"));
    }

    @Test
    void rejectsInvalidPageSizeBeforeSendingRequest(WireMockRuntimeInfo info) {
        assertThrows(IllegalArgumentException.class,
            () -> task(info, Property.ofValue(0), FetchType.FETCH).run(runContextFactory.of()));
        assertThrows(IllegalArgumentException.class,
            () -> task(info, Property.ofValue(1001), FetchType.FETCH).run(runContextFactory.of()));

        verify(0, getRequestedFor(urlPathEqualTo("/v2/serverless")));
    }

    @Test
    void reportsMissingReadScope(WireMockRuntimeInfo info) {
        stubFor(get(urlEqualTo("/v2/serverless?limit=100"))
            .willReturn(aResponse().withStatus(403).withHeader("Content-Type", "application/problem+json")
                .withBody("{\"title\":\"Forbidden\"}")));

        HttpClientResponseException error = assertThrows(HttpClientResponseException.class,
            () -> task(info, FetchType.FETCH).run(runContextFactory.of()));

        assertEquals(403, error.getResponse().getStatus().getCode());
        assertTrue(error.getMessage().contains("required scope"));
        verify(1, getRequestedFor(urlPathEqualTo("/v2/serverless")));
    }

    private static void stubJson(String url, String body) {
        stubFor(get(urlEqualTo(url)).willReturn(aResponse().withStatus(200)
            .withHeader("Content-Type", "application/json").withBody(body)));
    }

    private static List task(WireMockRuntimeInfo info, FetchType fetchType) {
        return task(info, Property.ofValue(100), fetchType);
    }

    private static List task(WireMockRuntimeInfo info, Property<Integer> limit, FetchType fetchType) {
        return TestList.builder()
            .id("list-endpoints")
            .type(List.class.getName())
            .apiKey(Property.ofValue("local-test-key"))
            .apiBaseUrl(Property.ofValue(info.getHttpsBaseUrl()))
            .limit(limit)
            .fetchType(Property.ofValue(fetchType))
            .build();
    }

    @SuperBuilder
    @NoArgsConstructor
    public static class TestList extends List {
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
