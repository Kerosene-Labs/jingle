package com.kerosenelabs.jingle.ui;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Transport-neutral HTTP response produced by {@link WebUi}. The transport encodes the body as UTF-8 and names the
 * content type. A redirect has neither a content type nor a body.
 */
public record WebResponse(int status, Content content, Map<String, String> headers, String body) {
    public enum Content { HTML, CSS, JAVASCRIPT }

    public WebResponse {
        headers = headers == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(headers));
    }
}
