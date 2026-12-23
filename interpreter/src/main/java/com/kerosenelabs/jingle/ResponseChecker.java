package com.kerosenelabs.jingle;

import com.kerosenelabs.jingle.Ast.*;
import com.kerosenelabs.jingle.SourceError.FieldMismatch;
import com.kerosenelabs.jingle.SourceError.Mismatch;

import java.util.LinkedHashMap;
import java.util.List;

/** Check every success branch against its declared shape, including branches that cannot run today. */
final class ResponseChecker {
    /** Prevents instantiation of this response checker utility. */
    private ResponseChecker() {}

    /**
     * Recursively verifies that all typed success returns in {@code block} match the endpoint's
     * declared response shape, appending any mismatches to {@code failures}.
     *
     * @param endpoint endpoint declaring the expected response shape
     * @param block    response block to inspect
     * @param failures collector for field mismatch diagnostics
     */
    static void check(Endpoint endpoint, Block block, List<SourceError> failures) {
        switch (block.result()) {
            case Match match -> match.arms().values().forEach(arm -> check(endpoint, arm, failures));
            case Branch branch -> {
                check(endpoint, branch.yes(), failures);
                check(endpoint, branch.no(), failures);
            }
            case Return response -> {
                if (response.typedSuccess()) checkFields(endpoint, response, failures);
            }
        }
    }

    /**
     * Compares each returned field of a typed success response against the endpoint's declared
     * {@link Shape}, recording {@link Mismatch#UNEXPECTED}, {@link Mismatch#WRONG_TYPE}, and
     * {@link Mismatch#MISSING} diagnostics in {@code failures}.
     *
     * @param endpoint endpoint declaring the expected response shape
     * @param response typed success return statement ({@code 200} or {@code 201})
     * @param failures collector for field mismatch diagnostics
     */
    private static void checkFields(Endpoint endpoint, Return response, List<SourceError> failures) {
        Shape shape = endpoint.responseType();
        String route = endpoint.name();
        String type = shape.name().text();
        var missing = new LinkedHashMap<>(shape.fields());
        for (var field : response.fields()) {
            var declaration = missing.remove(field.name());
            String actual = field.expression().type().spelling();
            if (declaration == null) {
                failures.add(new SourceError(field.key(), type + " has no field " + field.key().text() + " in " + route + ".",
                        new FieldMismatch(route, type, field.name(), Mismatch.UNEXPECTED, null, actual,
                                SemanticModel.at(shape.name()))));
            } else if (!declaration.type().equals(field.expression().type())) {
                String expected = declaration.type().spelling();
                failures.add(new SourceError(field.expression().first(),
                        type + "." + field.name() + " expects " + expected + " but " + route + " returned " + actual + ".",
                        new FieldMismatch(route, type, field.name(), Mismatch.WRONG_TYPE, expected, actual,
                                SemanticModel.at(declaration.name()))));
            }
        }
        for (var declaration : missing.values()) {
            String name = declaration.name().text();
            String expected = declaration.type().spelling();
            failures.add(new SourceError(response.closingBrace(),
                    "Missing " + type + "." + name + " (" + expected + ") in the " + response.status().text() + " response from " + route + ".",
                    new FieldMismatch(route, type, name, Mismatch.MISSING, expected, null,
                            SemanticModel.at(declaration.name()))));
        }
    }
}
