package io.kestra.plugin.runpod.gpu;

import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;
import com.github.tomakehurst.wiremock.junit5.WireMockTest;
import io.kestra.core.exceptions.IllegalVariableEvaluationException;
import io.kestra.core.http.client.HttpClientResponseException;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.property.Property;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.plugin.runpod.models.GpuCatalog;
import io.kestra.plugin.runpod.models.GpuCloud;
import io.kestra.plugin.runpod.models.GpuProduct;
import io.kestra.plugin.runpod.models.GpuType;
import io.kestra.core.utils.IdUtils;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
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
@WireMockTest(httpsEnabled = true)
class ListTest {
    private static final String CATALOG_PATH = "/v2/catalog/gpus";

    @Inject
    private RunContextFactory runContextFactory;

    @Test
    void listsAvailabilityForRenderedProductCountAndCloud(WireMockRuntimeInfo info) throws Exception {
        stubJson("?include=AVAILABILITY&product=POD&count=2&cloud=COMMUNITY", """
            {"gpus":[{"id":"NVIDIA GeForce RTX 4090","name":"RTX 4090","pool":"ADA_24",
                      "manufacturer":"NVIDIA","memory":24,"secure":true,"community":true,
                      "price":{"secure":0.44,"community":0.31,"serverless":1.1},
                      "maxCount":{"secure":8,"community":4},"availability":"LOW",
                      "dataCenters":[{"id":"US-KS-2","name":"US Kansas 2","availability":"MEDIUM"}],
                      "newApiField":"ignored"}]}
            """);

        List task = task(info, Property.ofExpression("{{ product }}"),
            Property.ofExpression("{{ count }}"), Property.ofExpression("{{ cloud }}"));
        GpuCatalog output = task.run(runContextFactory.of(Map.of(
            "product", "POD", "count", 2, "cloud", "COMMUNITY")));

        assertEquals(1, output.getGpus().size());
        GpuType gpu = output.getGpus().getFirst();
        assertEquals("NVIDIA GeForce RTX 4090", gpu.getId());
        assertEquals("LOW", gpu.getAvailability());
        assertEquals(new BigDecimal("0.31"), gpu.getPrice().get("community"));
        assertEquals(4, gpu.getMaxCount().get("community"));
        assertEquals("MEDIUM", gpu.getDataCenters().getFirst().getAvailability());
        verify(1, getRequestedFor(urlEqualTo(CATALOG_PATH +
            "?include=AVAILABILITY&product=POD&count=2&cloud=COMMUNITY"))
            .withHeader("Authorization", equalTo("Bearer local-test-key"))
            .withHeader("Accept", equalTo("application/json")));
    }

    @Test
    void defaultsToOneGpuOnSecureCloud(WireMockRuntimeInfo info) throws Exception {
        stubJson("?include=AVAILABILITY&product=POD&count=1&cloud=SECURE", """
            {"gpus":[{"id":"NVIDIA L4","price":{"secure":0.4},"availability":"HIGH"}]}
            """);

        List task = List.builder().id(IdUtils.create()).type(List.class.getName())
            .apiKey(Property.ofValue("local-test-key"))
            .apiBaseUrl(Property.ofValue(info.getHttpsBaseUrl()))
            .product(Property.ofValue(GpuProduct.POD))
            .build();

        assertEquals("HIGH", task.run(runContextFactory.of()).getGpus().getFirst().getAvailability());
        verify(1, getRequestedFor(urlEqualTo(CATALOG_PATH +
            "?include=AVAILABILITY&product=POD&count=1&cloud=SECURE")));
    }

    @Test
    void acceptsEmptyGpuCatalog(WireMockRuntimeInfo info) throws Exception {
        stubJson("?include=AVAILABILITY&product=SERVERLESS&count=1&cloud=SECURE", "{\"gpus\":[]}");

        GpuCatalog output = task(info, Property.ofValue(GpuProduct.SERVERLESS), Property.ofValue(1),
            Property.ofValue(GpuCloud.SECURE)).run(runContextFactory.of());

        assertTrue(output.getGpus().isEmpty());
    }

    @Test
    void rejectsInvalidFiltersBeforeSendingCredentials(WireMockRuntimeInfo info) {
        assertThrows(IllegalVariableEvaluationException.class, () -> task(info, Property.ofExpression("{{ product }}"),
            Property.ofValue(1), Property.ofValue(GpuCloud.SECURE)).run(runContextFactory.of(Map.of("product", "PODS"))));
        assertThrows(IllegalArgumentException.class, () -> task(info, Property.ofValue(GpuProduct.POD),
            Property.ofValue(0), Property.ofValue(GpuCloud.SECURE)).run(runContextFactory.of()));
        assertThrows(IllegalVariableEvaluationException.class, () -> task(info, Property.ofValue(GpuProduct.POD),
            Property.ofValue(1), Property.ofExpression("{{ cloud }}")).run(runContextFactory.of(Map.of("cloud", "PUBLIC"))));

        verify(0, getRequestedFor(urlPathEqualTo(CATALOG_PATH)));
    }

    @Test
    void doesNotTreatMissingAvailabilityAsNoCapacity(WireMockRuntimeInfo info) {
        stubJson("?include=AVAILABILITY&product=POD&count=1&cloud=SECURE", """
            {"gpus":[{"id":"NVIDIA L4","price":{"secure":0.4}}]}
            """);

        IllegalStateException error = assertThrows(IllegalStateException.class,
            () -> task(info, Property.ofValue(GpuProduct.POD), Property.ofValue(1),
                Property.ofValue(GpuCloud.SECURE)).run(runContextFactory.of()));

        assertTrue(error.getMessage().contains("missing id, price, or availability"));
    }

    @Test
    void rejectsMissingGpuArray(WireMockRuntimeInfo info) {
        stubJson("?include=AVAILABILITY&product=POD&count=1&cloud=SECURE", "{}");

        IllegalStateException error = assertThrows(IllegalStateException.class,
            () -> task(info, Property.ofValue(GpuProduct.POD), Property.ofValue(1),
                Property.ofValue(GpuCloud.SECURE)).run(runContextFactory.of()));

        assertTrue(error.getMessage().contains("missing gpus"));
    }

    @Test
    void reportsMissingCatalogReadScope(WireMockRuntimeInfo info) {
        stubFor(get(urlEqualTo(CATALOG_PATH + "?include=AVAILABILITY&product=POD&count=1&cloud=SECURE"))
            .willReturn(aResponse().withStatus(403).withHeader("Content-Type", "application/problem+json")
                .withBody("{\"title\":\"Forbidden\"}")));

        HttpClientResponseException error = assertThrows(HttpClientResponseException.class,
            () -> task(info, Property.ofValue(GpuProduct.POD), Property.ofValue(1),
                Property.ofValue(GpuCloud.SECURE)).run(runContextFactory.of()));

        assertEquals(403, error.getResponse().getStatus().getCode());
        assertTrue(error.getMessage().contains("required scope"));
    }

    private List task(WireMockRuntimeInfo info, Property<GpuProduct> product,
                          Property<Integer> count, Property<GpuCloud> cloud) {
        return List.builder().id(IdUtils.create()).type(List.class.getName())
            .apiKey(Property.ofValue("local-test-key"))
            .apiBaseUrl(Property.ofValue(info.getHttpsBaseUrl()))
            .product(product).count(count).cloud(cloud)
            .build();
    }

    private static void stubJson(String query, String body) {
        stubFor(get(urlEqualTo(CATALOG_PATH + query)).willReturn(aResponse().withStatus(200)
            .withHeader("Content-Type", "application/json").withBody(body)));
    }

}
