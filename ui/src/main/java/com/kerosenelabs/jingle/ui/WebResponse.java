package com.kerosenelabs.jingle.ui;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Transport-neutral HTTP response produced by {@link WebUi}. The transport encodes the body as UTF-8
 * and names the content type. A redirect has neither a content type nor a body.
 *
 * @param status  numeric HTTP status code
 * @param content response media type category, or {@code null} for bodyless redirects
 * @param headers immutable HTTP response header map
 * @param body    response body text, or {@code null} for bodyless responses
 */
public record WebResponse(int status, Content content, Map<String, String> headers, String body) {
    /** Content media types emitted by {@link WebUi}. */
    public enum Content { HTML, CSS, JAVASCRIPT }

    /**
     * Compact constructor that normalizes {@code headers} to an immutable copy.
     *
     * @param status  numeric HTTP status code
     * @param content response media type category, or {@code null}
     * @param headers optional response headers map
     * @param body    response body text, or {@code null}
     */
    public WebResponse {
        headers = headers == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(headers));
    }
}
