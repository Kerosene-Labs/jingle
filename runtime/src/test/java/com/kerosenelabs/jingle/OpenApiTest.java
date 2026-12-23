package com.kerosenelabs.jingle;

import com.kerosenelabs.jingle.project.Sources;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests OpenAPI 3.1 document generation in {@link OpenApi}.
 */
class OpenApiTest {
    /**
     * Verifies that {@link OpenApi#spec} produces an OpenAPI {@code 3.1.0} document for
     * the CRM example containing its nested section routes and {@code components} block.
     *
     * @throws Exception if loading the CRM example fails
     */
    @Test
    @SuppressWarnings("unchecked")
    void generatesOpenApi31SpecForCrmExample() throws Exception {
        Program program = Sources.load(Path.of("../docs/examples/crm"));
        Map<String, Object> spec = OpenApi.spec(program, "Fieldwork CRM");
        assertEquals("3.1.0", spec.get("openapi"));
        var paths = (Map<String, Object>) spec.get("paths");
        assertTrue(paths.containsKey("/api/sales/leads/qualify"));
        assertTrue(paths.containsKey("/api/sales/forecasts/commission"));
        assertTrue(paths.containsKey("/api/ops/notes"));
        assertTrue(spec.containsKey("components"));
    }
}
