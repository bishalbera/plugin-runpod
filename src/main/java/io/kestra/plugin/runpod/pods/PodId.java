package io.kestra.plugin.runpod.pods;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

final class PodId {
    private PodId() {
    }

    static String encodePathSegment(String podId) {
        if (podId == null || podId.isBlank()) {
            throw new IllegalArgumentException("Pod ID must not be blank");
        }
        if (podId.equals(".") || podId.equals("..")) {
            throw new IllegalArgumentException("Pod ID must be a single path segment");
        }

        return URLEncoder.encode(podId, StandardCharsets.UTF_8).replace("+", "%20");
    }
}
