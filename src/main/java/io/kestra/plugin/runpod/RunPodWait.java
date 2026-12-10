package io.kestra.plugin.runpod;

import io.kestra.core.http.HttpResponse;
import io.kestra.core.http.client.HttpClientRequestException;
import io.kestra.core.http.client.HttpClientResponseException;

import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Predicate;

/** Bounded waits and read-only status request retries. Mutating requests must never use this class. */
public final class RunPodWait {
    private static final int MAX_POLL_ATTEMPTS = 5;

    private RunPodWait() {
    }

    public static <T> T withHardDeadline(long timeoutNanos, String timeoutMessage, Callable<T> waiting) throws Exception {
        var executor = Executors.newVirtualThreadPerTaskExecutor();
        var future = executor.submit(waiting);
        try {
            return future.get(timeoutNanos, TimeUnit.NANOSECONDS);
        } catch (TimeoutException error) {
            throw new IllegalStateException(timeoutMessage, error);
        } catch (ExecutionException error) {
            if (error.getCause() instanceof Exception cause) {
                throw cause;
            }
            if (error.getCause() instanceof Error cause) {
                throw cause;
            }
            throw new IllegalStateException(timeoutMessage, error.getCause());
        } finally {
            future.cancel(true);
            executor.shutdownNow();
        }
    }

    public static void pauseBeforeDeadline(Duration delay, long startedAt, long timeoutNanos,
                                           String timeoutMessage) throws InterruptedException {
        var remainingNanos = timeoutNanos - (System.nanoTime() - startedAt);
        if (remainingNanos <= 0) {
            throw new IllegalStateException(timeoutMessage);
        }
        Thread.sleep(Duration.ofNanos(Math.min(delay.toNanos(), remainingNanos)));
        if (System.nanoTime() - startedAt >= timeoutNanos) {
            throw new IllegalStateException(timeoutMessage);
        }
    }

    /** Poll a resource until its caller-specific status check reports completion. */
    public static <T> T pollUntil(T initial, Duration interval, long timeoutNanos,
                                  BooleanSupplier cancelled, Predicate<T> completed,
                                  Function<T, String> timeoutMessage, StatusPoller<T> poller) throws Exception {
        var startedAt = System.nanoTime();
        var current = initial;
        while (true) {
            if (cancelled.getAsBoolean()) {
                throw new InterruptedException("RunPod wait was cancelled");
            }
            if (completed.test(current)) {
                return current;
            }
            var message = timeoutMessage.apply(current);
            pauseBeforeDeadline(interval, startedAt, timeoutNanos, message);
            current = poller.poll(current, startedAt, timeoutNanos);
        }
    }

    @FunctionalInterface
    public interface StatusPoller<T> {
        T poll(T current, long startedAt, long timeoutNanos) throws Exception;
    }

    public static <T> T retryGet(Callable<T> request, long startedAt, long timeoutNanos,
                                  String timeoutMessage) throws Exception {
        for (int attempt = 1; attempt <= MAX_POLL_ATTEMPTS; attempt++) {
            if (Thread.currentThread().isInterrupted()) {
                throw new InterruptedException("RunPod status check was interrupted");
            }
            Duration retryAfter = null;
            try {
                return request.call();
            } catch (HttpClientResponseException error) {
                var status = error.getResponse() == null ? 0 : error.getResponse().getStatus().getCode();
                if (status != 429 && status < 500) {
                    throw error;
                }
                if (attempt == MAX_POLL_ATTEMPTS) {
                    throw error;
                }
                if (status == 429) {
                    retryAfter = retryAfter(error.getResponse(), timeoutNanos);
                }
            } catch (HttpClientRequestException error) {
                if (attempt == MAX_POLL_ATTEMPTS) {
                    throw error;
                }
            } catch (RuntimeException error) {
                if (!(error.getCause() instanceof IOException) || attempt == MAX_POLL_ATTEMPTS) {
                    throw error;
                }
            }
            if (Thread.currentThread().isInterrupted()) {
                throw new InterruptedException("RunPod status check was interrupted");
            }
            var delay = retryAfter == null ? Duration.ofSeconds(1L << (attempt - 1)) : retryAfter;
            pauseBeforeDeadline(delay.plusMillis(ThreadLocalRandom.current().nextLong(1000)),
                startedAt, timeoutNanos, timeoutMessage);
        }
        throw new IllegalStateException("RunPod status check exhausted retries");
    }

    private static Duration retryAfter(HttpResponse<?> response, long timeoutNanos) {
        if (response == null || response.getHeaders() == null) {
            return null;
        }
        var value = response.getHeaders().firstValue("Retry-After").orElse(null);
        if (value == null) {
            return null;
        }
        try {
            var seconds = Long.parseLong(value.trim());
            return seconds >= 0 ? Duration.ofSeconds(Math.min(seconds, Math.max(1L, timeoutNanos / 1_000_000_000L))) : null;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }
}
