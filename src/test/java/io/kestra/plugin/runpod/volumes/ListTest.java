package io.kestra.plugin.runpod.volumes;

import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;
import com.github.tomakehurst.wiremock.junit5.WireMockTest;
import io.kestra.core.exceptions.IllegalVariableEvaluationException;
import io.kestra.core.http.client.HttpClient;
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
    @Inject
    private RunContextFactory runContextFactory;

    @Test
    void fetchesAllPagesWithRenderedPageSizeAndEncodedCursor(WireMockRuntimeInfo info) throws Exception {
        stubJson("/v2/network-volumes?limit=1", """
            {"networkVolumes":[{"id":"volume-1","name":"dataset","size":100,
                                 "dataCenter":"US-KS-2","type":"HIGH_PERFORMANCE"}],
             "pagination":{"nextCursor":"next+one","hasNextPage":true}}
            """);
        stubJson("/v2/network-volumes?limit=1&cursor=next%2Bone", """
            {"networkVolumes":[{"id":"volume-2","name":"checkpoints","size":50,
                                 "dataCenter":"EU-RO-1","type":"STANDARD"}],
             "pagination":{"nextCursor":null,"hasNextPage":false}}
            """);

        List task = task(info, Property.ofExpression("{{ pageSize }}"), FetchType.FETCH);
        List.Output output = task.run(runContextFactory.of(Map.of("pageSize", 1)));

        assertEquals(2L, output.getSize());
        assertEquals(2, output.getRows().size());
        assertEquals("volume-1", output.getRows().get(0).getId());
        assertEquals("HIGH_PERFORMANCE", output.getRows().get(0).getType());
        assertEquals("volume-2", output.getRows().get(1).getId());
        assertNull(output.getRow());
        assertNull(output.getUri());
        verify(1, getRequestedFor(urlEqualTo("/v2/network-volumes?limit=1"))
            .withHeader("Authorization", equalTo("Bearer local-test-key")));
        verify(1, getRequestedFor(urlEqualTo("/v2/network-volumes?limit=1&cursor=next%2Bone")));
        verify(2, getRequestedFor(urlPathEqualTo("/v2/network-volumes")));
    }

    @Test
    void fetchOneStopsAtFirstNonemptyPage(WireMockRuntimeInfo info) throws Exception {
        stubJson("/v2/network-volumes?limit=100", """
            {"networkVolumes":[],"pagination":{"nextCursor":"next","hasNextPage":true}}
            """);
        stubJson("/v2/network-volumes?limit=100&cursor=next", """
            {"networkVolumes":[{"id":"volume-2"}],
             "pagination":{"nextCursor":"later","hasNextPage":true}}
            """);

        List.Output output = task(info, FetchType.FETCH_ONE).run(runContextFactory.of());

        assertEquals("volume-2", output.getRow().getId());
        assertEquals(1L, output.getSize());
        assertNull(output.getRows());
        assertNull(output.getUri());
        verify(2, getRequestedFor(urlPathEqualTo("/v2/network-volumes")));
    }

    @Test
    void storeWritesVolumeRowsToKestraStorage(WireMockRuntimeInfo info) throws Exception {
        stubJson("/v2/network-volumes?limit=100", """
            {"networkVolumes":[{"id":"volume-1","size":100},{"id":"volume-2","size":50}],
             "pagination":{"nextCursor":"next","hasNextPage":true}}
            """);
        stubJson("/v2/network-volumes?limit=100&cursor=next", """
            {"networkVolumes":[{"id":"volume-3","size":25}],
             "pagination":{"nextCursor":null,"hasNextPage":false}}
            """);

        RunContext runContext = runContextFactory.of();
        List.Output output = task(info, FetchType.STORE).run(runContext);

        assertEquals(3L, output.getSize());
        assertNull(output.getRows());
        assertNull(output.getRow());
        assertNotNull(output.getUri());
        try (InputStream input = runContext.storage().getFile(output.getUri())) {
            java.util.List<Object> stored = FileSerde.readAll(input).collectList().block();
            assertNotNull(stored);
            assertEquals(3, stored.size());
            assertEquals("volume-1", ((Map<?, ?>) stored.get(0)).get("id"));
            assertEquals(50, ((Map<?, ?>) stored.get(1)).get("size"));
            assertEquals("volume-3", ((Map<?, ?>) stored.get(2)).get("id"));
        }
        verify(2, getRequestedFor(urlPathEqualTo("/v2/network-volumes")));
    }

    @Test
    void noneCountsAllPagesWithoutReturningVolumes(WireMockRuntimeInfo info) throws Exception {
        stubJson("/v2/network-volumes?limit=100", """
            {"networkVolumes":[{"id":"volume-1"}],
             "pagination":{"nextCursor":"next","hasNextPage":true}}
            """);
        stubJson("/v2/network-volumes?limit=100&cursor=next", """
            {"networkVolumes":[{"id":"volume-2"}],
             "pagination":{"nextCursor":null,"hasNextPage":false}}
            """);

        List.Output output = task(info, FetchType.NONE).run(runContextFactory.of());

        assertEquals(2L, output.getSize());
        assertNull(output.getRows());
        assertNull(output.getRow());
        assertNull(output.getUri());
        verify(2, getRequestedFor(urlPathEqualTo("/v2/network-volumes")));
    }

    @Test
    void rejectsMissingNextCursor(WireMockRuntimeInfo info) {
        stubJson("/v2/network-volumes?limit=100", """
            {"networkVolumes":[],"pagination":{"nextCursor":null,"hasNextPage":true}}
            """);

        IllegalStateException error = assertThrows(IllegalStateException.class,
            () -> task(info, FetchType.FETCH).run(runContextFactory.of()));

        assertTrue(error.getMessage().contains("next cursor"));
    }

    @Test
    void rejectsRepeatedCursor(WireMockRuntimeInfo info) {
        stubJson("/v2/network-volumes?limit=100", """
            {"networkVolumes":[],"pagination":{"nextCursor":"same","hasNextPage":true}}
            """);
        stubJson("/v2/network-volumes?limit=100&cursor=same", """
            {"networkVolumes":[],"pagination":{"nextCursor":"same","hasNextPage":true}}
            """);

        IllegalStateException error = assertThrows(IllegalStateException.class,
            () -> task(info, FetchType.FETCH).run(runContextFactory.of()));

        assertTrue(error.getMessage().contains("repeated"));
        verify(2, getRequestedFor(urlPathEqualTo("/v2/network-volumes")));
    }

    @Test
    void rejectsInvalidPageSizeBeforeSendingRequest(WireMockRuntimeInfo info) {
        assertThrows(IllegalArgumentException.class,
            () -> task(info, Property.ofValue(0), FetchType.FETCH).run(runContextFactory.of()));
        assertThrows(IllegalArgumentException.class,
            () -> task(info, Property.ofValue(1001), FetchType.FETCH).run(runContextFactory.of()));

        verify(0, getRequestedFor(urlPathEqualTo("/v2/network-volumes")));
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
            .id("list-volumes")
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
