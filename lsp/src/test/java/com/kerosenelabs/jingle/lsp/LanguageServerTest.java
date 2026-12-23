package com.kerosenelabs.jingle.lsp;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertThrows;

/** Tests transport-level safety guards in {@link LanguageServer}. */
class LanguageServerTest {
    /** Verifies frames declaring an oversized {@code Content-Length} are rejected before allocating the body buffer. */
    @Test
    void rejectsOversizedFramesWithoutAllocatingTheBody() {
        var input = new ByteArrayInputStream("Content-Length: 99999999\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
        assertThrows(IOException.class, () -> new LanguageServer(new ObjectMapper()).listen(input, OutputStream.nullOutputStream()));
    }
}
