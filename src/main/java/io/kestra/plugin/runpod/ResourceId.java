package io.kestra.plugin.runpod;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

public final class ResourceId {
    private ResourceId() {
    }

    public static String encodePathSegment(String id, String resourceName) {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException(resourceName + " ID must not be blank");
        }
        if (id.equals(".") || id.equals("..")) {
            throw new IllegalArgumentException(resourceName + " ID must be a single path segment");
        }

        return URLEncoder.encode(id, StandardCharsets.UTF_8).replace("+", "%20");
    }
}
