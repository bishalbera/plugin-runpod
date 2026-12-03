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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@KestraTest
@WireMockTest(httpsEnabled = true)
class ListTest {
    private static final String FIRST_URL = "/v2/pods?limit=1&includeClusterPods=true";
    private static final String SECOND_URL = FIRST_URL + "&cursor=next%2Bone";

    @Inject
    private RunContextFactory runContextFactory;

    @Test
    void fetchesEveryPageAndAggregatesRows(WireMockRuntimeInfo wireMockRuntimeInfo) throws Exception {
        stubJson(FIRST_URL, """
            {"pods":[{"id":"pod-1","name":"first","status":"RUNNING"}],
             "pagination":{"nextCursor":"next+one","hasNextPage":true}}
            """);
        stubJson(SECOND_URL, """
            {"pods":[{"id":"pod-2","name":"second","status":"EXITED"}],
             "pagination":{"nextCursor":null,"hasNextPage":false}}
            """);

        List task = task(wireMockRuntimeInfo, Property.ofExpression("{{ pageSize }}"),
            Property.ofExpression("{{ includeClusterPods }}"), FetchType.FETCH);
        List.Output output = task.run(runContextFactory.of(Map.of("pageSize", 1, "includeClusterPods", true)));

        assertEquals(2L, output.getSize());
        assertEquals(2, output.getRows().size());
        assertEquals("pod-1", output.getRows().get(0).getId());
        assertEquals("pod-2", output.getRows().get(1).getId());
        assertNull(output.getRow());
        assertNull(output.getUri());
        verify(1, getRequestedFor(urlEqualTo(FIRST_URL))
            .withHeader("Authorization", equalTo("Bearer local-test-key")));
        verify(1, getRequestedFor(urlEqualTo(SECOND_URL))
            .withHeader("Authorization", equalTo("Bearer local-test-key")));
        verify(2, getRequestedFor(urlPathEqualTo("/v2/pods")));
    }

    @Test
    void fetchOneStopsAfterFirstNonEmptyPage(WireMockRuntimeInfo wireMockRuntimeInfo) throws Exception {
        String first = "/v2/pods?limit=100&includeClusterPods=false";
        stubJson(first, """
            {"pods":[],"pagination":{"nextCursor":"next","hasNextPage":true}}
            """);
        stubJson(first + "&cursor=next", """
            {"pods":[{"id":"pod-2"}],"pagination":{"nextCursor":"later","hasNextPage":true}}
            """);

        List.Output output = task(wireMockRuntimeInfo, FetchType.FETCH_ONE).run(runContextFactory.of());

        assertEquals("pod-2", output.getRow().getId());
        assertEquals(1L, output.getSize());
        assertNull(output.getRows());
        assertNull(output.getUri());
        verify(2, getRequestedFor(urlPathEqualTo("/v2/pods")));
    }

    @Test
    void storeWritesPodsFromAllPagesToKestraStorage(WireMockRuntimeInfo wireMockRuntimeInfo) throws Exception {
        String first = "/v2/pods?limit=100&includeClusterPods=false";
        stubJson(first, """
            {"pods":[{"id":"pod-1","name":"first"}],
             "pagination":{"nextCursor":"next","hasNextPage":true}}
            """);
        stubJson(first + "&cursor=next", """
            {"pods":[{"id":"pod-2","name":"second"}],
             "pagination":{"nextCursor":null,"hasNextPage":false}}
            """);

        RunContext runContext = runContextFactory.of();
        List.Output output = task(wireMockRuntimeInfo, FetchType.STORE).run(runContext);

        assertEquals(2L, output.getSize());
        assertNull(output.getRows());
        assertNull(output.getRow());
        assertNotNull(output.getUri());
        try (InputStream input = runContext.storage().getFile(output.getUri())) {
            java.util.List<Object> stored = FileSerde.readAll(input).collectList().block();
            assertNotNull(stored);
            assertEquals(2, stored.size());
            assertEquals("pod-1", ((Map<?, ?>) stored.get(0)).get("id"));
            assertEquals("pod-2", ((Map<?, ?>) stored.get(1)).get("id"));
        }
        verify(2, getRequestedFor(urlPathEqualTo("/v2/pods")));
    }

    @Test
    void noneCountsEveryPageWithoutReturningPods(WireMockRuntimeInfo wireMockRuntimeInfo) throws Exception {
        String first = "/v2/pods?limit=100&includeClusterPods=false";
        stubJson(first, """
            {"pods":[{"id":"pod-1"}],
             "pagination":{"nextCursor":"next","hasNextPage":true}}
            """);
        stubJson(first + "&cursor=next", """
            {"pods":[{"id":"pod-2"}],
             "pagination":{"nextCursor":null,"hasNextPage":false}}
            """);

        List.Output output = task(wireMockRuntimeInfo, FetchType.NONE).run(runContextFactory.of());

        assertEquals(2L, output.getSize());
        assertNull(output.getRows());
        assertNull(output.getRow());
        assertNull(output.getUri());
        verify(2, getRequestedFor(urlPathEqualTo("/v2/pods")));
    }

    @Test
    void rejectsMissingPaginationFlag(WireMockRuntimeInfo wireMockRuntimeInfo) {
        stubJson("/v2/pods?limit=100&includeClusterPods=false", """
            {"pods":[],"pagination":{"nextCursor":null}}
            """);

        IllegalStateException error = assertThrows(IllegalStateException.class,
            () -> task(wireMockRuntimeInfo, FetchType.FETCH).run(runContextFactory.of()));

        assertTrue(error.getMessage().contains("hasNextPage"));
    }

    @Test
    void rejectsMissingCursorWhenMorePagesAreAdvertised(WireMockRuntimeInfo wireMockRuntimeInfo) {
        stubJson("/v2/pods?limit=100&includeClusterPods=false", """
            {"pods":[],"pagination":{"nextCursor":null,"hasNextPage":true}}
            """);

        IllegalStateException error = assertThrows(IllegalStateException.class,
            () -> task(wireMockRuntimeInfo, FetchType.FETCH).run(runContextFactory.of()));

        assertTrue(error.getMessage().contains("next cursor"));
    }

    @Test
    void rejectsRepeatedCursorInsteadOfLoopingForever(WireMockRuntimeInfo wireMockRuntimeInfo) {
        String first = "/v2/pods?limit=100&includeClusterPods=false";
        stubJson(first, """
            {"pods":[{"id":"pod-1"}],
             "pagination":{"nextCursor":"same","hasNextPage":true}}
            """);
        stubJson(first + "&cursor=same", """
            {"pods":[{"id":"pod-2"}],
             "pagination":{"nextCursor":"same","hasNextPage":true}}
            """);

        IllegalStateException error = assertThrows(IllegalStateException.class,
            () -> task(wireMockRuntimeInfo, FetchType.FETCH).run(runContextFactory.of()));

        assertTrue(error.getMessage().contains("repeated"));
        verify(2, getRequestedFor(urlPathEqualTo("/v2/pods")));
    }

    @Test
    void rejectsInvalidPageSizeBeforeSendingARequest(WireMockRuntimeInfo wireMockRuntimeInfo) {
        List task = task(wireMockRuntimeInfo, Property.ofValue(1001),
            Property.ofValue(false), FetchType.FETCH);

        assertThrows(IllegalArgumentException.class, () -> task.run(runContextFactory.of()));
        verify(0, getRequestedFor(urlPathEqualTo("/v2/pods")));
    }

    @Test
    void explainsRateLimitAndRetryAfter(WireMockRuntimeInfo wireMockRuntimeInfo) {
        stubFor(get(urlEqualTo("/v2/pods?limit=100&includeClusterPods=false"))
            .willReturn(aResponse().withStatus(429).withHeader("Retry-After", "1")
                .withBody("{\"detail\":\"rate limit exceeded\"}")));

        HttpClientResponseException error = assertThrows(HttpClientResponseException.class,
            () -> task(wireMockRuntimeInfo, FetchType.FETCH).run(runContextFactory.of()));

        assertTrue(error.getMessage().contains("rate limit"));
        assertTrue(error.getMessage().contains("Retry after 1 second(s)"));
    }

    private static void stubJson(String url, String body) {
        stubFor(get(urlEqualTo(url))
            .willReturn(aResponse()
                .withStatus(200)
                .withHeader("Content-Type", "application/json")
                .withBody(body)));
    }

    private static List task(WireMockRuntimeInfo wireMockRuntimeInfo, FetchType fetchType) {
        return task(wireMockRuntimeInfo, Property.ofValue(100), Property.ofValue(false), fetchType);
    }

    private static List task(WireMockRuntimeInfo wireMockRuntimeInfo, Property<Integer> limit,
                             Property<Boolean> includeClusterPods, FetchType fetchType) {
        return TestList.builder()
            .id("list-pods")
            .type(List.class.getName())
            .apiKey(Property.ofValue("local-test-key"))
            .apiBaseUrl(Property.ofValue(wireMockRuntimeInfo.getHttpsBaseUrl()))
            .limit(limit)
            .includeClusterPods(includeClusterPods)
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
