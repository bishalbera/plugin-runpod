package io.kestra.plugin.runpod.pods;

import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;
import com.github.tomakehurst.wiremock.junit5.WireMockTest;
import com.github.tomakehurst.wiremock.http.Fault;
import io.kestra.core.exceptions.IllegalVariableEvaluationException;
import io.kestra.core.http.client.HttpClientResponseException;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.property.Property;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.plugin.runpod.models.Pod;
import io.kestra.plugin.runpod.models.PodWaitStatus;
import io.kestra.core.utils.IdUtils;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.delete;
import static com.github.tomakehurst.wiremock.client.WireMock.deleteRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.moreThanOrExactly;
import static com.github.tomakehurst.wiremock.client.WireMock.findAll;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static com.github.tomakehurst.wiremock.client.WireMock.verify;
import static com.github.tomakehurst.wiremock.stubbing.Scenario.STARTED;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@KestraTest
@WireMockTest(httpsEnabled = true)
class CreateTest {
    private static final String TEST_API_KEY = "local-test-key";

    @Inject
    private RunContextFactory runContextFactory;

    @Test
    void createsGpuPodAndReturnsItsInitialState(WireMockRuntimeInfo wireMockRuntimeInfo) throws Exception {
        stubFor(post(urlEqualTo("/v2/pods"))
            .willReturn(aResponse().withStatus(201)
                .withHeader("Content-Type", "application/json")
                .withBody("{\"id\":\"pod-123\",\"name\":\"training\",\"status\":\"PROVISIONING\"}")));

        Create task = task(wireMockRuntimeInfo,
            Property.ofExpression("{{ name }}"),
            Property.ofValue("runpod/pytorch:1.0"),
            Property.ofValue("NVIDIA GeForce RTX 4090"),
            Property.ofExpression("{{ count }}"));
        Pod output = task.run(runContextFactory.of(Map.of("name", "training", "count", 2)));

        assertEquals("pod-123", output.getId());
        assertEquals("training", output.getName());
        assertEquals("PROVISIONING", output.getStatus());
        verify(1, postRequestedFor(urlEqualTo("/v2/pods"))
            .withHeader("Authorization", equalTo("Bearer " + TEST_API_KEY))
            .withHeader("Accept", equalTo("application/json"))
            .withHeader("Content-Type", containing("application/json"))
            .withRequestBody(equalToJson("""
                {"name":"training","image":"runpod/pytorch:1.0",
                 "gpu":{"id":"NVIDIA GeForce RTX 4090","count":2}}
                """)));
        verify(0, getRequestedFor(urlPathMatching("/v2/pods/.*")));
    }

    @Test
    void sendsNetworkVolumeEnvironmentAndPortsAndReturnsConnectionDetails(WireMockRuntimeInfo info) throws Exception {
        stubFor(post(urlEqualTo("/v2/pods"))
            .willReturn(aResponse().withStatus(201).withHeader("Content-Type", "application/json")
                .withBody("""
                    {"id":"pod-123","status":"PROVISIONING","ports":["22/tcp"],"dataCenterId":"US-KS-2",
                     "ssh":{"proxy":{"host":"ssh.runpod.io","port":22,"username":"pod-123","command":"ssh pod-123@ssh.runpod.io"},"direct":null},
                     "runtime":{"ports":[{"private":22,"public":34446,"type":"tcp","ip":"192.0.2.4"}]}}
                    """)));
        Create task = Create.builder().id(IdUtils.create()).type(Create.class.getName())
            .apiKey(Property.ofValue(TEST_API_KEY))
            .apiBaseUrl(Property.ofValue(info.getHttpsBaseUrl()))
            .name(Property.ofValue("training"))
            .image(Property.ofValue("image:1"))
            .gpuType(Property.ofValue("NVIDIA GeForce RTX 4090"))
            .networkVolumeId(Property.ofValue("volume-123"))
            .networkVolumeMountPath(Property.ofValue("/datasets"))
            .env(Property.ofValue(Map.of("MODEL_NAME", "llama")))
            .ports(Property.ofValue(List.of("22/tcp")))
            .build();

        Pod output = task.run(runContextFactory.of());

        assertEquals("US-KS-2", output.getDataCenterId());
        assertEquals(List.of("22/tcp"), output.getPorts());
        assertEquals("ssh.runpod.io", output.getSsh().getProxy().getHost());
        assertEquals(22, output.getRuntime().getPorts().getFirst().getPrivatePort());
        assertEquals(34446, output.getRuntime().getPorts().getFirst().getPublicPort());
        verify(1, postRequestedFor(urlEqualTo("/v2/pods"))
            .withRequestBody(equalToJson("""
                {"name":"training","image":"image:1","gpu":{"id":"NVIDIA GeForce RTX 4090","count":1},
                 "mounts":{"network":[{"volumeId":"volume-123","path":"/datasets"}]},
                 "env":{"MODEL_NAME":"llama"},"ports":["22/tcp"]}
                """)));
    }

    @Test
    void rejectsNetworkVolumeWithoutAbsoluteMountPathBeforeCreatingPod(WireMockRuntimeInfo info) {
        Create task = Create.builder().id(IdUtils.create()).type(Create.class.getName())
            .apiKey(Property.ofValue(TEST_API_KEY))
            .apiBaseUrl(Property.ofValue(info.getHttpsBaseUrl()))
            .name(Property.ofValue("training"))
            .image(Property.ofValue("image:1"))
            .gpuType(Property.ofValue("NVIDIA GeForce RTX 4090"))
            .networkVolumeId(Property.ofValue("volume-123"))
            .networkVolumeMountPath(Property.ofValue("relative"))
            .build();

        assertThrows(IllegalArgumentException.class, () -> task.run(runContextFactory.of()));
        verify(0, postRequestedFor(urlEqualTo("/v2/pods")));
    }

    @Test
    void defaultsToOneGpu(WireMockRuntimeInfo wireMockRuntimeInfo) throws Exception {
        stubFor(post(urlEqualTo("/v2/pods"))
            .willReturn(aResponse().withStatus(201)
                .withHeader("Content-Type", "application/json")
                .withBody("{\"id\":\"pod-123\",\"status\":\"PROVISIONING\"}")));

        Create task = Create.builder()
            .id(IdUtils.create())
            .type(Create.class.getName())
            .apiKey(Property.ofValue(TEST_API_KEY))
            .apiBaseUrl(Property.ofValue(wireMockRuntimeInfo.getHttpsBaseUrl()))
            .name(Property.ofValue("training"))
            .image(Property.ofValue("image:1"))
            .gpuType(Property.ofValue("NVIDIA GeForce RTX 4090"))
            .build();

        task.run(runContextFactory.of());

        verify(1, postRequestedFor(urlEqualTo("/v2/pods"))
            .withRequestBody(equalToJson("""
                {"name":"training","image":"image:1",
                 "gpu":{"id":"NVIDIA GeForce RTX 4090","count":1}}
                """)));
    }

    @Test
    void waitsThroughStartingUntilRunning(WireMockRuntimeInfo wireMockRuntimeInfo) throws Exception {
        stubCreatedPod();
        stubFor(get(urlEqualTo("/v2/pods/pod-123"))
            .inScenario("pod-readiness")
            .whenScenarioStateIs(STARTED)
            .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                .withBody("{\"id\":\"pod-123\",\"status\":\"STARTING\"}"))
            .willSetStateTo("ready"));
        stubFor(get(urlEqualTo("/v2/pods/pod-123"))
            .inScenario("pod-readiness")
            .whenScenarioStateIs("ready")
            .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                .withBody("{\"id\":\"pod-123\",\"status\":\"RUNNING\"}")));

        Create task = waitingTask(wireMockRuntimeInfo, Duration.ofSeconds(5), Duration.ofMillis(10));
        Pod output = task.run(runContextFactory.of());

        assertEquals("RUNNING", output.getStatus());
        verify(1, postRequestedFor(urlEqualTo("/v2/pods")));
        verify(2, getRequestedFor(urlEqualTo("/v2/pods/pod-123"))
            .withHeader("Authorization", equalTo("Bearer " + TEST_API_KEY)));
        verify(0, deleteRequestedFor(urlEqualTo("/v2/pods/pod-123")));
    }

    @Test
    void retriesRateLimitedStatusPollAfterRetryAfter(WireMockRuntimeInfo wireMockRuntimeInfo) throws Exception {
        stubCreatedPod();
        stubFor(get(urlEqualTo("/v2/pods/pod-123"))
            .inScenario("rate-limited-poll")
            .whenScenarioStateIs(STARTED)
            .willReturn(aResponse().withStatus(429).withHeader("Retry-After", "2")
                .withHeader("Content-Type", "application/problem+json")
                .withBody("{\"title\":\"Too Many Requests\"}"))
            .willSetStateTo("rate-limited-again"));
        stubFor(get(urlEqualTo("/v2/pods/pod-123"))
            .inScenario("rate-limited-poll")
            .whenScenarioStateIs("rate-limited-again")
            .willReturn(aResponse().withStatus(429).withHeader("Retry-After", "2")
                .withHeader("Content-Type", "application/problem+json")
                .withBody("{\"title\":\"Too Many Requests\"}"))
            .willSetStateTo("ready"));
        stubFor(get(urlEqualTo("/v2/pods/pod-123"))
            .inScenario("rate-limited-poll")
            .whenScenarioStateIs("ready")
            .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                .withBody("{\"id\":\"pod-123\",\"status\":\"RUNNING\"}")));

        Create task = waitingTask(wireMockRuntimeInfo, Duration.ofSeconds(10), Duration.ofMillis(10));
        assertEquals("RUNNING", task.run(runContextFactory.of()).getStatus());

        verify(1, postRequestedFor(urlEqualTo("/v2/pods")));
        verify(3, getRequestedFor(urlEqualTo("/v2/pods/pod-123")));
        verify(0, deleteRequestedFor(urlEqualTo("/v2/pods/pod-123")));
    }

    @Test
    void retryAfterCannotExtendWaitBeyondTimeout(WireMockRuntimeInfo wireMockRuntimeInfo) {
        stubCreatedPod();
        stubFor(get(urlEqualTo("/v2/pods/pod-123"))
            .willReturn(aResponse().withStatus(429).withHeader("Retry-After", "3")
                .withHeader("Content-Type", "application/problem+json")
                .withBody("{\"title\":\"Too Many Requests\"}")));
        stubDeletedPod();

        IllegalStateException error = assertThrows(IllegalStateException.class,
            () -> waitingTask(wireMockRuntimeInfo, Duration.ofMillis(200), Duration.ofMillis(1))
                .run(runContextFactory.of()));

        assertTrue(error.getCause().getMessage().contains("Timed out"));
        verify(1, getRequestedFor(urlEqualTo("/v2/pods/pod-123")));
        verify(1, deleteRequestedFor(urlEqualTo("/v2/pods/pod-123")));
    }

    @Test
    void retriesServerErrorOnGetButNotOnPost(WireMockRuntimeInfo wireMockRuntimeInfo) throws Exception {
        stubCreatedPod();
        stubFor(get(urlEqualTo("/v2/pods/pod-123"))
            .inScenario("server-error-poll")
            .whenScenarioStateIs(STARTED)
            .willReturn(aResponse().withStatus(500).withHeader("Content-Type", "application/problem+json")
                .withBody("{\"title\":\"Server Error\"}"))
            .willSetStateTo("ready"));
        stubFor(get(urlEqualTo("/v2/pods/pod-123"))
            .inScenario("server-error-poll")
            .whenScenarioStateIs("ready")
            .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                .withBody("{\"id\":\"pod-123\",\"status\":\"RUNNING\"}")));

        Create task = waitingTask(wireMockRuntimeInfo, Duration.ofSeconds(5), Duration.ofMillis(10));
        assertEquals("RUNNING", task.run(runContextFactory.of()).getStatus());

        verify(1, postRequestedFor(urlEqualTo("/v2/pods")));
        verify(2, getRequestedFor(urlEqualTo("/v2/pods/pod-123")));
    }

    @Test
    void recoversFromNetworkFailureDuringGet(WireMockRuntimeInfo wireMockRuntimeInfo) throws Exception {
        stubCreatedPod();
        stubFor(get(urlEqualTo("/v2/pods/pod-123"))
            .inScenario("connection-reset-poll")
            .whenScenarioStateIs(STARTED)
            .willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER))
            .willSetStateTo("ready"));
        stubFor(get(urlEqualTo("/v2/pods/pod-123"))
            .inScenario("connection-reset-poll")
            .whenScenarioStateIs("ready")
            .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                .withBody("{\"id\":\"pod-123\",\"status\":\"RUNNING\"}")));

        Create task = waitingTask(wireMockRuntimeInfo, Duration.ofSeconds(5), Duration.ofMillis(10));
        assertEquals("RUNNING", task.run(runContextFactory.of()).getStatus());

        verify(1, postRequestedFor(urlEqualTo("/v2/pods")));
        verify(0, deleteRequestedFor(urlEqualTo("/v2/pods/pod-123")));
    }

    @Test
    void doesNotRetryNonRateLimitedClientError(WireMockRuntimeInfo wireMockRuntimeInfo) {
        stubCreatedPod();
        stubFor(get(urlEqualTo("/v2/pods/pod-123"))
            .willReturn(aResponse().withStatus(403).withHeader("Content-Type", "application/problem+json")
                .withBody("{\"title\":\"Forbidden\"}")));
        stubDeletedPod();

        IllegalStateException error = assertThrows(IllegalStateException.class,
            () -> waitingTask(wireMockRuntimeInfo, Duration.ofSeconds(5), Duration.ofMillis(10)).run(runContextFactory.of()));

        assertTrue(error.getCause() instanceof HttpClientResponseException);
        assertEquals(403, ((HttpClientResponseException) error.getCause()).getResponse().getStatus().getCode());
        verify(1, getRequestedFor(urlEqualTo("/v2/pods/pod-123")));
        verify(1, deleteRequestedFor(urlEqualTo("/v2/pods/pod-123")));
    }

    @Test
    void capsConsecutiveGetRetriesAndCleansUp(WireMockRuntimeInfo wireMockRuntimeInfo) {
        stubCreatedPod();
        stubFor(get(urlEqualTo("/v2/pods/pod-123"))
            .willReturn(aResponse().withStatus(500).withHeader("Content-Type", "application/problem+json")
                .withBody("{\"title\":\"Server Error\"}")));
        stubDeletedPod();

        IllegalStateException error = assertThrows(IllegalStateException.class,
            () -> waitingTask(wireMockRuntimeInfo, Duration.ofSeconds(30), Duration.ofMillis(10)).run(runContextFactory.of()));

        assertTrue(error.getMessage().contains("pod-123"));
        assertEquals(500, ((HttpClientResponseException) error.getCause()).getResponse().getStatus().getCode());
        verify(1, postRequestedFor(urlEqualTo("/v2/pods")));
        verify(5, getRequestedFor(urlEqualTo("/v2/pods/pod-123")));
        verify(1, deleteRequestedFor(urlEqualTo("/v2/pods/pod-123")));
    }

    @Test
    void deletesCreatedPodWhenWaitTimesOut(WireMockRuntimeInfo wireMockRuntimeInfo) {
        stubCreatedPod();
        stubFor(get(urlEqualTo("/v2/pods/pod-123"))
            .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                .withBody("{\"id\":\"pod-123\",\"status\":\"STARTING\"}")));
        stubDeletedPod();

        IllegalStateException error = assertThrows(IllegalStateException.class,
            () -> waitingTask(wireMockRuntimeInfo, Duration.ofMillis(150), Duration.ofMillis(20)).run(runContextFactory.of()));

        assertTrue(error.getMessage().contains("pod-123"));
        assertTrue(error.getMessage().contains("Pod termination succeeded"));
        assertTrue(error.getCause().getMessage().contains("Timed out"));
        verify(moreThanOrExactly(1), getRequestedFor(urlEqualTo("/v2/pods/pod-123")));
        verify(1, deleteRequestedFor(urlEqualTo("/v2/pods/pod-123")));
    }

    @Test
    void deletesCreatedPodOnTerminalState(WireMockRuntimeInfo wireMockRuntimeInfo) {
        stubCreatedPod();
        stubFor(get(urlEqualTo("/v2/pods/pod-123"))
            .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                .withBody("{\"id\":\"pod-123\",\"status\":\"ERROR\"}")));
        stubDeletedPod();

        IllegalStateException error = assertThrows(IllegalStateException.class,
            () -> waitingTask(wireMockRuntimeInfo, Duration.ofSeconds(5), Duration.ofMillis(10)).run(runContextFactory.of()));

        assertTrue(error.getCause().getMessage().contains("terminal state ERROR"));
        verify(1, deleteRequestedFor(urlEqualTo("/v2/pods/pod-123")));
    }

    @Test
    void retainsCreatedPodIdWhenCleanupFails(WireMockRuntimeInfo wireMockRuntimeInfo) {
        stubCreatedPod();
        stubFor(get(urlEqualTo("/v2/pods/pod-123"))
            .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                .withBody("{\"id\":\"pod-123\",\"status\":\"ERROR\"}")));
        stubFor(delete(urlEqualTo("/v2/pods/pod-123"))
            .willReturn(aResponse().withStatus(500).withHeader("Content-Type", "application/problem+json")
                .withBody("{\"title\":\"Server error\"}")));

        IllegalStateException error = assertThrows(IllegalStateException.class,
            () -> waitingTask(wireMockRuntimeInfo, Duration.ofSeconds(5), Duration.ofMillis(10)).run(runContextFactory.of()));

        assertTrue(error.getMessage().contains("pod-123"));
        assertTrue(error.getMessage().contains("Pod termination failed"));
        assertEquals(1, error.getSuppressed().length);
        verify(1, deleteRequestedFor(urlEqualTo("/v2/pods/pod-123")));
    }

    @Test
    void doesNotClaimCleanupWhenDeleteCannotFindPod(WireMockRuntimeInfo wireMockRuntimeInfo) {
        stubCreatedPod();
        stubFor(get(urlEqualTo("/v2/pods/pod-123"))
            .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                .withBody("{\"id\":\"pod-123\",\"status\":\"ERROR\"}")));
        stubFor(delete(urlEqualTo("/v2/pods/pod-123"))
            .willReturn(aResponse().withStatus(404).withHeader("Content-Type", "application/problem+json")
                .withBody("{\"title\":\"Not Found\"}")));

        IllegalStateException error = assertThrows(IllegalStateException.class,
            () -> waitingTask(wireMockRuntimeInfo, Duration.ofSeconds(5), Duration.ofMillis(10)).run(runContextFactory.of()));

        assertTrue(error.getMessage().contains("pod-123"));
        assertTrue(error.getMessage().contains("Pod termination failed"));
        assertEquals(1, error.getSuppressed().length);
    }

    @Test
    void killTerminatesCreatedPodWithoutDuplicateDelete(WireMockRuntimeInfo wireMockRuntimeInfo) throws Exception {
        stubCreatedPod();
        stubFor(get(urlEqualTo("/v2/pods/pod-123"))
            .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                .withBody("{\"id\":\"pod-123\",\"status\":\"STARTING\"}")));
        stubDeletedPod();
        Create task = waitingTask(wireMockRuntimeInfo, Duration.ofSeconds(5), Duration.ofMillis(20));
        ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
        try {
            Future<Pod> running = executor.submit(() -> task.run(runContextFactory.of()));
            for (int attempt = 0; attempt < 100 && findAll(postRequestedFor(urlEqualTo("/v2/pods"))).isEmpty(); attempt++) {
                Thread.sleep(10);
            }
            assertEquals(1, findAll(postRequestedFor(urlEqualTo("/v2/pods"))).size());
            task.kill();
            assertThrows(ExecutionException.class, () -> running.get(2, TimeUnit.SECONDS));
            for (int attempt = 0; attempt < 100 && findAll(deleteRequestedFor(urlEqualTo("/v2/pods/pod-123"))).isEmpty(); attempt++) {
                Thread.sleep(10);
            }
            verify(1, deleteRequestedFor(urlEqualTo("/v2/pods/pod-123")));
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void rejectsUnsupportedWaitStatusBeforeCreatingPod(WireMockRuntimeInfo wireMockRuntimeInfo) {
        Create task = Create.builder()
            .id(IdUtils.create())
            .type(Create.class.getName())
            .apiKey(Property.ofValue(TEST_API_KEY))
            .apiBaseUrl(Property.ofValue(wireMockRuntimeInfo.getHttpsBaseUrl()))
            .name(Property.ofValue("training"))
            .image(Property.ofValue("image:1"))
            .gpuType(Property.ofValue("NVIDIA GeForce RTX 4090"))
            .waitForStatus(Property.ofExpression("{{ unsupportedStatus }}"))
            .build();

        assertThrows(IllegalVariableEvaluationException.class, () -> task.run(runContextFactory.of(Map.of("unsupportedStatus", "STARTING"))));
        verify(0, postRequestedFor(urlEqualTo("/v2/pods")));
    }

    @Test
    void rejectsNonpositiveWaitDurationsBeforeCreatingPod(WireMockRuntimeInfo wireMockRuntimeInfo) {
        assertThrows(IllegalArgumentException.class,
            () -> waitingTask(wireMockRuntimeInfo, Duration.ZERO, Duration.ofSeconds(1)).run(runContextFactory.of()));
        assertThrows(IllegalArgumentException.class,
            () -> waitingTask(wireMockRuntimeInfo, Duration.ofSeconds(5), Duration.ofSeconds(-1)).run(runContextFactory.of()));

        verify(0, postRequestedFor(urlEqualTo("/v2/pods")));
    }

    @Test
    void rejectsInvalidInputsBeforeSendingARequest(WireMockRuntimeInfo wireMockRuntimeInfo) {
        for (String name : new String[] {"", " "}) {
            assertThrows(IllegalArgumentException.class,
                () -> task(wireMockRuntimeInfo, Property.ofValue(name), Property.ofValue("image:1"),
                    Property.ofValue("NVIDIA GeForce RTX 4090"), Property.ofValue(1))
                    .run(runContextFactory.of()));
        }
        for (int count : new int[] {0, 1025}) {
            assertThrows(IllegalArgumentException.class,
                () -> task(wireMockRuntimeInfo, Property.ofValue("training"), Property.ofValue("image:1"),
                    Property.ofValue("NVIDIA GeForce RTX 4090"), Property.ofValue(count))
                    .run(runContextFactory.of()));
        }
        assertThrows(IllegalArgumentException.class,
            () -> task(wireMockRuntimeInfo, Property.ofValue("training"), Property.ofValue(" "),
                Property.ofValue("NVIDIA GeForce RTX 4090"), Property.ofValue(1))
                .run(runContextFactory.of()));
        assertThrows(IllegalArgumentException.class,
            () -> task(wireMockRuntimeInfo, Property.ofValue("training"), Property.ofValue("image:1"),
                Property.ofValue(" "), Property.ofValue(1))
                .run(runContextFactory.of()));

        verify(0, postRequestedFor(urlEqualTo("/v2/pods")));
    }

    @Test
    void rejectsQueuedResponseAsDifferentResourceType(WireMockRuntimeInfo wireMockRuntimeInfo) {
        stubFor(post(urlEqualTo("/v2/pods"))
            .willReturn(aResponse().withStatus(202)
                .withHeader("Content-Type", "application/json")
                .withBody("{\"id\":\"queued-123\",\"status\":\"QUEUED\",\"podId\":null}")));

        IllegalStateException error = assertThrows(IllegalStateException.class,
            () -> task(wireMockRuntimeInfo).run(runContextFactory.of()));

        assertTrue(error.getMessage().contains("queued the create request (202)"));
    }

    @Test
    void rejectsCreatedPodWithoutId(WireMockRuntimeInfo wireMockRuntimeInfo) {
        stubFor(post(urlEqualTo("/v2/pods"))
            .willReturn(aResponse().withStatus(201)
                .withHeader("Content-Type", "application/json")
                .withBody("{\"name\":\"training\",\"status\":\"PROVISIONING\"}")));

        IllegalStateException error = assertThrows(IllegalStateException.class,
            () -> task(wireMockRuntimeInfo).run(runContextFactory.of()));

        assertTrue(error.getMessage().contains("missing id"));
    }

    @Test
    void rejectsNullCreatedPod(WireMockRuntimeInfo wireMockRuntimeInfo) {
        stubFor(post(urlEqualTo("/v2/pods"))
            .willReturn(aResponse().withStatus(201)
                .withHeader("Content-Type", "application/json")
                .withBody("null")));

        IllegalStateException error = assertThrows(IllegalStateException.class,
            () -> task(wireMockRuntimeInfo).run(runContextFactory.of()));

        assertTrue(error.getMessage().contains("empty Pod create response"));
    }

    @Test
    void doesNotRepeatCreateAfterServerError(WireMockRuntimeInfo wireMockRuntimeInfo) {
        stubFor(post(urlEqualTo("/v2/pods"))
            .willReturn(aResponse().withStatus(503)
                .withHeader("Content-Type", "application/problem+json")
                .withBody("{\"title\":\"Server error\"}")));

        HttpClientResponseException error = assertThrows(HttpClientResponseException.class,
            () -> task(wireMockRuntimeInfo).run(runContextFactory.of()));

        assertEquals(503, error.getResponse().getStatus().getCode());
        verify(1, postRequestedFor(urlEqualTo("/v2/pods")));
    }

    private Create task(WireMockRuntimeInfo wireMockRuntimeInfo) {
        return task(wireMockRuntimeInfo, Property.ofValue("training"), Property.ofValue("image:1"),
            Property.ofValue("NVIDIA GeForce RTX 4090"), Property.ofValue(1));
    }

    private Create waitingTask(WireMockRuntimeInfo wireMockRuntimeInfo, Duration timeout, Duration pollInterval) {
        return Create.builder()
            .id(IdUtils.create())
            .type(Create.class.getName())
            .apiKey(Property.ofValue(TEST_API_KEY))
            .apiBaseUrl(Property.ofValue(wireMockRuntimeInfo.getHttpsBaseUrl()))
            .name(Property.ofValue("training"))
            .image(Property.ofValue("image:1"))
            .gpuType(Property.ofValue("NVIDIA GeForce RTX 4090"))
            .waitForStatus(Property.ofValue(PodWaitStatus.RUNNING))
            .waitTimeout(Property.ofValue(timeout))
            .pollInterval(Property.ofValue(pollInterval))
            .build();
    }

    private void stubCreatedPod() {
        stubFor(post(urlEqualTo("/v2/pods"))
            .willReturn(aResponse().withStatus(201).withHeader("Content-Type", "application/json")
                .withBody("{\"id\":\"pod-123\",\"status\":\"PROVISIONING\"}")));
    }

    private void stubDeletedPod() {
        stubFor(delete(urlEqualTo("/v2/pods/pod-123"))
            .willReturn(aResponse().withStatus(204)));
    }

    private Create task(WireMockRuntimeInfo wireMockRuntimeInfo, Property<String> name,
                        Property<String> image, Property<String> gpuType, Property<Integer> gpuCount) {
        return Create.builder()
            .id(IdUtils.create())
            .type(Create.class.getName())
            .apiKey(Property.ofValue(TEST_API_KEY))
            .apiBaseUrl(Property.ofValue(wireMockRuntimeInfo.getHttpsBaseUrl()))
            .name(name)
            .image(image)
            .gpuType(gpuType)
            .gpuCount(gpuCount)
            .build();
    }

}
