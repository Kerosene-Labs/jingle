package com.kerosenelabs.jingle.ui;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Transport-neutral HTTP response produced by {@link WebUi}.
 * The {@code contentType} is not duplicated inside {@code headers}.
 */
public record WebResponse(int status, String contentType, Map<String, String> headers, String body) {
    public WebResponse {
        headers = headers == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(headers));
    }
}
