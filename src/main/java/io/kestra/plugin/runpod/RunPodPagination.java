package io.kestra.plugin.runpod;

import io.kestra.core.models.tasks.common.FetchType;
import io.kestra.core.runners.RunContext;
import io.kestra.core.serializers.FileSerde;
import io.kestra.plugin.runpod.models.Pagination;

import java.io.BufferedOutputStream;
import java.io.OutputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

public final class RunPodPagination {
    private static final int MAX_PAGES = 10_000;

    private RunPodPagination() {
    }

    @FunctionalInterface
    public interface PageFetcher<T> {
        Page<T> fetch(String cursor) throws Exception;
    }

    public record Page<T>(List<T> items, Pagination pagination) {
    }

    public record Result<T>(List<T> rows, T row, long size, URI uri) {
    }

    public static <T> Result<T> fetch(RunContext runContext, FetchType fetchType, String resource,
                                      PageFetcher<T> pageFetcher) throws Exception {
        List<T> rows = fetchType == FetchType.FETCH ? new ArrayList<>() : null;
        T row = null;
        long size = 0;
        String cursor = null;
        var seenCursors = new HashSet<String>();
        Path storedFile = fetchType == FetchType.STORE ?
            runContext.workingDir().createTempFile(".ion").toFile().toPath() : null;

        try (OutputStream storedRows = storedFile == null ? null :
            new BufferedOutputStream(Files.newOutputStream(storedFile), FileSerde.BUFFER_SIZE)) {
            int pageCount = 0;
            while (true) {
                if (++pageCount > MAX_PAGES) {
                    throw new IllegalStateException("RunPod " + resource + " listing exceeded " + MAX_PAGES + " pages");
                }
                var page = pageFetcher.fetch(cursor);
                if (page == null || page.items() == null || page.pagination() == null) {
                    throw new IllegalStateException("RunPod returned a " + resource + " page missing items or pagination");
                }
                var pagination = page.pagination();
                if (pagination.getHasNextPage() == null) {
                    throw new IllegalStateException("RunPod returned " + resource + " pagination without hasNextPage");
                }
                if (fetchType == FetchType.FETCH_ONE && !page.items().isEmpty()) {
                    row = page.items().getFirst();
                    size = 1;
                    break;
                }
                for (T item : page.items()) {
                    if (fetchType == FetchType.FETCH) {
                        rows.add(item);
                    } else if (fetchType == FetchType.STORE) {
                        FileSerde.write(storedRows, item);
                    }
                    size++;
                }
                if (!pagination.getHasNextPage()) {
                    break;
                }
                var nextCursor = pagination.getNextCursor();
                if (nextCursor == null || nextCursor.isBlank()) {
                    throw new IllegalStateException("RunPod reported another " + resource + " page without a next cursor");
                }
                if (!seenCursors.add(nextCursor)) {
                    throw new IllegalStateException("RunPod repeated a " + resource + " pagination cursor");
                }
                cursor = nextCursor;
            }
        }
        var uri = storedFile == null ? null : runContext.storage().putFile(storedFile.toFile());
        return new Result<>(rows, row, size, uri);
    }
}
