package com.kerosenelabs.jingle.lsp;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertThrows;

class LanguageServerTest {
    @Test
    void rejectsOversizedFramesWithoutAllocatingTheBody() {
        var input = new ByteArrayInputStream("Content-Length: 99999999\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
        assertThrows(IOException.class, () -> new LanguageServer(new ObjectMapper()).listen(input, OutputStream.nullOutputStream()));
    }
}
