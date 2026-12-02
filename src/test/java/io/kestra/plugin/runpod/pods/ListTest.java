package io.kestra.plugin.runpod.pods;

import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;
import com.github.tomakehurst.wiremock.junit5.WireMockTest;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.property.Property;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.plugin.runpod.models.PodPage;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@KestraTest
@WireMockTest
class ListTest {
    private static final String FIRST_URL = "/v2/pods?limit=1&includeClusterPods=true";
    private static final String SECOND_URL = FIRST_URL + "&cursor=next%2Bone";

    @Inject
    private RunContextFactory runContextFactory;

    @Test
    void returnsOnlyTheRequestedPageAndItsCursor(WireMockRuntimeInfo wireMockRuntimeInfo) throws Exception {
        stubJson(FIRST_URL, """
            {"pods":[{"id":"pod-1","name":"first","status":"RUNNING","env":{"TOKEN":"hidden"}}],
             "pagination":{"nextCursor":"next+one","hasNextPage":true}}
            """);
        List task = task(wireMockRuntimeInfo, Property.ofExpression("{{ pageSize }}"),
            Property.ofExpression("{{ includeClusterPods }}"), null);
        PodPage output = task.run(runContextFactory.of(Map.of("pageSize", 1, "includeClusterPods", true)));

        assertEquals(1, output.getPods().size());
        assertEquals("pod-1", output.getPods().get(0).getId());
        assertEquals("next+one", output.getPagination().getNextCursor());
        assertTrue(output.getPagination().getHasNextPage());
        verify(1, getRequestedFor(urlEqualTo(FIRST_URL))
            .withHeader("Authorization", equalTo("Bearer local-test-key")));
        verify(1, getRequestedFor(urlPathEqualTo("/v2/pods")));
    }

    @Test
    void forwardsRenderedCursorAndReturnsFinalPage(WireMockRuntimeInfo wireMockRuntimeInfo) throws Exception {
        stubJson(SECOND_URL, """
            {"pods":[{"id":"pod-2","name":"second","status":"EXITED"}],
             "pagination":{"nextCursor":null,"hasNextPage":false}}
            """);

        List task = task(wireMockRuntimeInfo, Property.ofValue(1),
            Property.ofValue(true), Property.ofExpression("{{ nextCursor }}"));
        PodPage output = task.run(runContextFactory.of(Map.of("nextCursor", "next+one")));

        assertEquals("pod-2", output.getPods().get(0).getId());
        assertEquals(false, output.getPagination().getHasNextPage());
        verify(1, getRequestedFor(urlEqualTo(SECOND_URL))
            .withHeader("Authorization", equalTo("Bearer local-test-key")));
        verify(1, getRequestedFor(urlPathEqualTo("/v2/pods")));
    }

    @Test
    void rejectsMissingPaginationFlag(WireMockRuntimeInfo wireMockRuntimeInfo) {
        stubJson("/v2/pods?limit=100&includeClusterPods=false", """
            {"pods":[],"pagination":{"nextCursor":null}}
            """);

        IllegalStateException error = assertThrows(IllegalStateException.class,
            () -> task(wireMockRuntimeInfo).run(runContextFactory.of()));

        assertTrue(error.getMessage().contains("hasNextPage"));
    }

    @Test
    void rejectsMissingCursorWhenMorePagesAreAdvertised(WireMockRuntimeInfo wireMockRuntimeInfo) {
        stubJson("/v2/pods?limit=100&includeClusterPods=false", """
            {"pods":[],"pagination":{"nextCursor":null,"hasNextPage":true}}
            """);

        IllegalStateException error = assertThrows(IllegalStateException.class,
            () -> task(wireMockRuntimeInfo).run(runContextFactory.of()));

        assertTrue(error.getMessage().contains("next cursor"));
    }

    @Test
    void rejectsBlankCursorBeforeSendingARequest(WireMockRuntimeInfo wireMockRuntimeInfo) {
        List task = task(wireMockRuntimeInfo, Property.ofValue(100),
            Property.ofValue(false), Property.ofValue(" "));

        assertThrows(IllegalArgumentException.class, () -> task.run(runContextFactory.of()));
        verify(0, getRequestedFor(urlPathEqualTo("/v2/pods")));
    }

    @Test
    void rejectsInvalidPageSizeBeforeSendingARequest(WireMockRuntimeInfo wireMockRuntimeInfo) {
        List task = task(wireMockRuntimeInfo, Property.ofValue(1001), Property.ofValue(false));

        assertThrows(IllegalArgumentException.class, () -> task.run(runContextFactory.of()));
        verify(0, getRequestedFor(urlPathEqualTo("/v2/pods")));
    }

    private static void stubJson(String url, String body) {
        stubFor(get(urlEqualTo(url))
            .willReturn(aResponse()
                .withStatus(200)
                .withHeader("Content-Type", "application/json")
                .withBody(body)));
    }

    private static List task(WireMockRuntimeInfo wireMockRuntimeInfo) {
        return task(wireMockRuntimeInfo, Property.ofValue(100), Property.ofValue(false), null);
    }

    private static List task(WireMockRuntimeInfo wireMockRuntimeInfo, Property<Integer> limit,
                             Property<Boolean> includeClusterPods) {
        return task(wireMockRuntimeInfo, limit, includeClusterPods, null);
    }

    private static List task(WireMockRuntimeInfo wireMockRuntimeInfo, Property<Integer> limit,
                             Property<Boolean> includeClusterPods, Property<String> cursor) {
        return List.builder()
            .id("list-pods")
            .type(List.class.getName())
            .apiKey(Property.ofValue("local-test-key"))
            .apiBaseUrl(Property.ofValue(wireMockRuntimeInfo.getHttpBaseUrl()))
            .limit(limit)
            .includeClusterPods(includeClusterPods)
            .cursor(cursor)
            .build();
    }
}
