package io.kestra.plugin.runpod.endpoints;

import com.github.tomakehurst.wiremock.http.Fault;
import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;
import com.github.tomakehurst.wiremock.junit5.WireMockTest;
import io.kestra.core.http.client.HttpClientResponseException;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.property.Property;
import io.kestra.core.runners.RunContext;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.plugin.runpod.models.ServerlessJob;
import io.kestra.core.utils.IdUtils;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.findAll;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.verify;
import static com.github.tomakehurst.wiremock.stubbing.Scenario.STARTED;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@KestraTest
@WireMockTest(httpsEnabled = true)
class RunTest {
    private static final String KEY = "local-test-key";
    private static final String RUN_PATH = "/v2/ep-123/run";
    private static final String STATUS_PATH = "/v2/ep-123/status/job-123";
    private static final String CANCEL_PATH = "/v2/ep-123/cancel/job-123";

    @Inject
    private RunContextFactory runContextFactory;

    @Test
    void submitsOnceAndReturnsJobIdWithoutPolling(WireMockRuntimeInfo info) throws Exception {
        stubSubmitted();

        ServerlessJob output = task(info, false).run(runContextFactory.of());

        assertEquals("job-123", output.getId());
        assertEquals("IN_QUEUE", output.getStatus());
        verify(1, postRequestedFor(urlEqualTo(RUN_PATH))
            .withHeader("Authorization", equalTo("Bearer " + KEY))
            .withHeader("Accept", equalTo("application/json"))
            .withHeader("Content-Type", containing("application/json"))
            .withRequestBody(equalToJson("{\"input\":{\"prompt\":\"hello\"}}")));
        verify(0, getRequestedFor(urlEqualTo(STATUS_PATH)));
        verify(0, postRequestedFor(urlEqualTo(CANCEL_PATH)));
    }

    @Test
    void storesLargeJobResultOutsideExecutionOutput(WireMockRuntimeInfo info) throws Exception {
        String payload = "x".repeat(1024 * 1024 + 1);
        stubFor(post(urlEqualTo(RUN_PATH)).willReturn(aResponse().withStatus(200)
            .withHeader("Content-Type", "application/json")
            .withBody("{\"id\":\"job-123\",\"status\":\"COMPLETED\",\"output\":{\"data\":\"" + payload + "\"}}")));

        RunContext runContext = runContextFactory.of();
        ServerlessJob result = task(info, false).run(runContext);

        assertNull(result.getOutput());
        assertNotNull(result.getOutputUri());
        try (var input = runContext.storage().getFile(result.getOutputUri())) {
            assertEquals("{\"data\":\"" + payload + "\"}", new String(input.readAllBytes(), StandardCharsets.UTF_8));
        }
        verify(1, postRequestedFor(urlEqualTo(RUN_PATH)));
    }

    @Test
    void rendersInputAndEndpointId(WireMockRuntimeInfo info) throws Exception {
        stubSubmitted();
        Run task = Run.builder()
            .id(IdUtils.create()).type(Run.class.getName())
            .apiKey(Property.ofValue(KEY))
            .workloadBaseUrl(Property.ofValue(info.getHttpsBaseUrl()))
            .endpointId(Property.ofExpression("{{ endpointId }}"))
            .input(Property.ofExpression("{\"prompt\":\"{{ prompt }}\"}"))
            .build();

        assertEquals("job-123", task.run(runContextFactory.of(Map.of("endpointId", "ep-123", "prompt", "rendered"))).getId());
        verify(1, postRequestedFor(urlEqualTo(RUN_PATH))
            .withRequestBody(equalToJson("{\"input\":{\"prompt\":\"rendered\"}}")));
    }

    @Test
    void waitsThroughQueueAndProgressToCompletion(WireMockRuntimeInfo info) throws Exception {
        stubSubmitted();
        stubFor(get(urlEqualTo(STATUS_PATH)).inScenario("job-progress")
            .whenScenarioStateIs(STARTED)
            .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                .withBody("{\"id\":\"job-123\",\"status\":\"IN_PROGRESS\"}"))
            .willSetStateTo("done"));
        stubFor(get(urlEqualTo(STATUS_PATH)).inScenario("job-progress")
            .whenScenarioStateIs("done")
            .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                .withBody("{\"id\":\"job-123\",\"status\":\"COMPLETED\",\"output\":{\"tokens\":[1,2]}}")));

        Run task = task(info, true);
        ServerlessJob output = task.run(runContextFactory.of());

        assertEquals("COMPLETED", output.getStatus());
        assertEquals(Map.of("tokens", java.util.List.of(1, 2)), output.getOutput());
        verify(1, postRequestedFor(urlEqualTo(RUN_PATH)));
        verify(2, getRequestedFor(urlEqualTo(STATUS_PATH)).withHeader("Authorization", equalTo("Bearer " + KEY)));
        verify(0, postRequestedFor(urlEqualTo(CANCEL_PATH)));
    }

    @Test
    void terminalFailureIncludesJobIdWithoutCancellingAgain(WireMockRuntimeInfo info) {
        stubSubmitted();
        stubFor(get(urlEqualTo(STATUS_PATH)).willReturn(aResponse().withStatus(200)
            .withHeader("Content-Type", "application/json")
            .withBody("{\"id\":\"job-123\",\"status\":\"FAILED\"}")));

        IllegalStateException error = assertThrows(IllegalStateException.class,
            () -> task(info, true).run(runContextFactory.of()));

        assertTrue(error.getMessage().contains("job-123"));
        assertTrue(error.getMessage().contains("FAILED"));
        verify(0, postRequestedFor(urlEqualTo(CANCEL_PATH)));
    }

    @Test
    void timeoutAttemptsCancellationAndRetainsJobId(WireMockRuntimeInfo info) {
        stubSubmitted();
        stubFor(get(urlEqualTo(STATUS_PATH)).willReturn(aResponse().withStatus(200)
            .withHeader("Content-Type", "application/json")
            .withBody("{\"id\":\"job-123\",\"status\":\"IN_QUEUE\"}")));
        stubCancelled();
        Run task = task(info, true, Property.ofValue("ep-123"), Duration.ofMillis(120));

        IllegalStateException error = assertThrows(IllegalStateException.class,
            () -> task.run(runContextFactory.of()));

        assertTrue(error.getMessage().contains("job-123"));
        assertTrue(error.getMessage().contains("Job cancellation succeeded"));
        assertTrue(error.getCause().getMessage().contains("Timed out"));
        verify(1, postRequestedFor(urlEqualTo(CANCEL_PATH)));
    }

    @Test
    void killCancelsSubmittedJobOnce(WireMockRuntimeInfo info) throws Exception {
        stubSubmitted();
        stubFor(get(urlEqualTo(STATUS_PATH)).willReturn(aResponse().withStatus(200)
            .withHeader("Content-Type", "application/json")
            .withBody("{\"id\":\"job-123\",\"status\":\"IN_QUEUE\"}")));
        stubCancelled();
        Run task = task(info, true);
        ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
        try {
            Future<ServerlessJob> running = executor.submit(() -> task.run(runContextFactory.of()));
            for (int attempt = 0; attempt < 100 && findAll(postRequestedFor(urlEqualTo(RUN_PATH))).isEmpty(); attempt++) {
                Thread.sleep(10);
            }
            assertEquals(1, findAll(postRequestedFor(urlEqualTo(RUN_PATH))).size());
            task.kill();
            assertThrows(ExecutionException.class, () -> running.get(2, TimeUnit.SECONDS));
            for (int attempt = 0; attempt < 100 && findAll(postRequestedFor(urlEqualTo(CANCEL_PATH))).isEmpty(); attempt++) {
                Thread.sleep(10);
            }
            verify(1, postRequestedFor(urlEqualTo(CANCEL_PATH)));
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void cancellationFailureIsReportedWithoutHidingJobId(WireMockRuntimeInfo info) {
        stubSubmitted();
        stubFor(get(urlEqualTo(STATUS_PATH)).willReturn(aResponse().withStatus(403)
            .withHeader("Content-Type", "application/json").withBody("{\"error\":\"forbidden\"}")));
        stubFor(post(urlEqualTo(CANCEL_PATH)).willReturn(aResponse().withStatus(403)
            .withHeader("Content-Type", "application/json").withBody("{\"error\":\"forbidden\"}")));

        IllegalStateException error = assertThrows(IllegalStateException.class,
            () -> task(info, true).run(runContextFactory.of()));

        assertTrue(error.getMessage().contains("job-123"));
        assertTrue(error.getMessage().contains("cancellation failed"));
        assertEquals(1, error.getSuppressed().length);
        verify(1, getRequestedFor(urlEqualTo(STATUS_PATH)));
        verify(1, postRequestedFor(urlEqualTo(CANCEL_PATH)));
    }

    @Test
    void retriesRateLimitedStatusGetOnly(WireMockRuntimeInfo info) throws Exception {
        stubSubmitted();
        stubFor(get(urlEqualTo(STATUS_PATH)).inScenario("rate-limit")
            .whenScenarioStateIs(STARTED)
            .willReturn(aResponse().withStatus(429).withHeader("Retry-After", "2"))
            .willSetStateTo("ready"));
        stubFor(get(urlEqualTo(STATUS_PATH)).inScenario("rate-limit")
            .whenScenarioStateIs("ready")
            .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                .withBody("{\"id\":\"job-123\",\"status\":\"COMPLETED\",\"output\":null}")));

        Run task = task(info, true);
        assertEquals("COMPLETED", task.run(runContextFactory.of()).getStatus());
        // Kestra's HTTP client handles Retry-After before returning the second GET.
        verify(1, postRequestedFor(urlEqualTo(RUN_PATH)));
        verify(2, getRequestedFor(urlEqualTo(STATUS_PATH)));
    }

    @Test
    void neverResubmitsOnServerError(WireMockRuntimeInfo info) {
        stubFor(post(urlEqualTo(RUN_PATH)).willReturn(aResponse().withStatus(503)
            .withHeader("Content-Type", "application/json").withBody("{\"error\":\"unavailable\"}")));

        HttpClientResponseException error = assertThrows(HttpClientResponseException.class,
            () -> task(info, false).run(runContextFactory.of()));

        assertEquals(503, error.getResponse().getStatus().getCode());
        assertTrue(error.getMessage().contains("do not submit it again blindly"));
        verify(1, postRequestedFor(urlEqualTo(RUN_PATH)));
    }

    @Test
    void acceptsQueuedSubmissionWithAcceptedStatus(WireMockRuntimeInfo info) throws Exception {
        stubFor(post(urlEqualTo(RUN_PATH)).willReturn(aResponse().withStatus(202)
            .withHeader("Content-Type", "application/json")
            .withBody("{\"id\":\"job-123\",\"status\":\"IN_QUEUE\"}")));

        assertEquals("job-123", task(info, false).run(runContextFactory.of()).getId());
        verify(1, postRequestedFor(urlEqualTo(RUN_PATH)));
    }

    @Test
    void missingJobIdInSuccessResponseDoesNotCauseResubmission(WireMockRuntimeInfo info) {
        stubFor(post(urlEqualTo(RUN_PATH)).willReturn(aResponse().withStatus(200)
            .withHeader("Content-Type", "application/json")
            .withBody("{\"status\":\"IN_QUEUE\"}")));

        IllegalStateException error = assertThrows(IllegalStateException.class,
            () -> task(info, false).run(runContextFactory.of()));

        assertTrue(error.getMessage().contains("may still be running"));
        verify(1, postRequestedFor(urlEqualTo(RUN_PATH)));
    }

    @Test
    void neverResubmitsAfterLostResponse(WireMockRuntimeInfo info) {
        stubFor(post(urlEqualTo(RUN_PATH)).willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));

        IllegalStateException error = assertThrows(IllegalStateException.class,
            () -> task(info, false).run(runContextFactory.of()));

        assertTrue(error.getMessage().contains("may have been queued"));
        verify(1, postRequestedFor(urlEqualTo(RUN_PATH)));
    }

    @Test
    void rejectsInvalidIdAndDurationBeforeSubmission(WireMockRuntimeInfo info) {
        Run invalidId = task(info, false, Property.ofValue(".."), Duration.ofSeconds(10));
        assertThrows(IllegalArgumentException.class, () -> invalidId.run(runContextFactory.of()));

        Run invalidTimeout = task(info, false, Property.ofValue("ep-123"), Duration.ZERO);
        assertThrows(IllegalArgumentException.class, () -> invalidTimeout.run(runContextFactory.of()));
        verify(0, postRequestedFor(urlEqualTo(RUN_PATH)));
    }

    private Run task(WireMockRuntimeInfo info, boolean wait) {
        return task(info, wait, Property.ofValue("ep-123"), Duration.ofSeconds(10));
    }

    private Run task(WireMockRuntimeInfo info, boolean wait, Property<String> endpointId, Duration timeout) {
        return Run.builder()
            .id(IdUtils.create()).type(Run.class.getName())
            .apiKey(Property.ofValue(KEY))
            .workloadBaseUrl(Property.ofValue(info.getHttpsBaseUrl()))
            .endpointId(endpointId)
            .input(Property.ofValue(Map.of("prompt", "hello")))
            .waitForCompletion(Property.ofValue(wait))
            .waitTimeout(Property.ofValue(timeout))
            .pollInterval(Property.ofValue(Duration.ofMillis(10)))
            .build();
    }

    private void stubSubmitted() {
        stubFor(post(urlEqualTo(RUN_PATH)).willReturn(aResponse().withStatus(200)
            .withHeader("Content-Type", "application/json")
            .withBody("{\"id\":\"job-123\",\"status\":\"IN_QUEUE\"}")));
    }

    private void stubCancelled() {
        stubFor(post(urlEqualTo(CANCEL_PATH)).willReturn(aResponse().withStatus(200)
            .withHeader("Content-Type", "application/json")
            .withBody("{\"id\":\"job-123\",\"status\":\"CANCELLED\"}")));
    }

}
