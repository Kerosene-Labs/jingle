package com.kerosenelabs.jingle;

import com.kerosenelabs.jingle.Lexer.Kind;
import com.kerosenelabs.jingle.Lexer.Token;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Focused parser for Jingle access-control declarations:
 * <ul>
 *   <li>Persistent resource {@code access} blocks ({@code has ...}, {@code public has ...}, {@code role "NAME" has ...}).</li>
 *   <li>Endpoint {@code allow} overrides ({@code allow public}, {@code allow role "NAME"}), defaulting to {@code "authenticated"}.</li>
 * </ul>
 */
final class AccessParser {
    private final Parser parser;

    /**
     * Creates an access parser sharing the active {@link Parser} token cursor.
     *
     * @param parser parent parser supplying token navigation and string decoding helpers
     */
    AccessParser(Parser parser) {
        this.parser = parser;
    }

    /**
     * Parsed operations and normalized policy strings produced from a persistent resource's
     * {@code access} block.
     *
     * @param operations  declared CRUD operations mapped to the token where each was declared
     * @param accessRules declared CRUD operations mapped to {@code "public"}, {@code "authenticated"}, or {@code "role:<name>"}
     */
    record Rules(Map<Storage.Operation, Token> operations, Map<Storage.Operation, String> accessRules) {}

    /**
     * Parses an optional {@code access} block on a persistent resource.
     *
     * <p>Returns empty maps if no {@code access} block is present. Rejects empty blocks, duplicate
     * operations, unknown operation keywords, {@code authenticated}, and legacy
     * {@code allow ... to ...} lines.</p>
     *
     * @return immutable operations and access-policy maps
     * @throws SourceError with {@code JGL210} or {@code JGL104} on invalid access declarations
     */
    Rules parseAccessBlock() {
        var operations = new LinkedHashMap<Storage.Operation, Token>();
        var accessRules = new LinkedHashMap<Storage.Operation, String>();
        if (parser.take("access")) {
            parser.endLine();
            parser.open();
            if (parser.at(Kind.DEDENT) || parser.at(Kind.EOF)) {
                throw new SourceError(parser.current(), "JGL210", "Add at least one rule inside the 'access' block.");
            }
            while (!parser.at(Kind.DEDENT) && !parser.at(Kind.EOF)) {
                Token ruleStart = parser.current();
                String access;
                if (parser.take("public")) {
                    access = "public";
                } else if (parser.current().kind() == Kind.NAME && parser.current().text().equals("role")) {
                    access = parseRoleRule();
                } else if (parser.current().kind() == Kind.NAME && parser.current().text().equals("authenticated")) {
                    throw new SourceError(ruleStart, "JGL104",
                            "Authentication is now the default; write 'has ...' instead of 'authenticated'.");
                } else {
                    access = "authenticated";
                }
                parser.expect("has");
                if (parser.current().kind() == Kind.NAME && parser.current().text().equals("all")) {
                    Token allToken = parser.advance();
                    for (Storage.Operation operation : Storage.Operation.values()) {
                        if (operations.putIfAbsent(operation, allToken) != null) {
                            throw new SourceError(allToken, "JGL210",
                                    "Operation '" + operation.name().toLowerCase(Locale.ROOT)
                                            + "' already has an access rule.");
                        }
                        accessRules.put(operation, access);
                    }
                } else {
                    do {
                        Token action = parser.current();
                        Storage.Operation operation;
                        try {
                            operation = Storage.Operation.valueOf(action.text().toUpperCase(Locale.ROOT));
                            if (!action.text().equals(operation.name().toLowerCase(Locale.ROOT))) {
                                throw new IllegalArgumentException();
                            }
                        } catch (IllegalArgumentException invalid) {
                            throw new SourceError(action, "JGL210",
                                    "Expected all, create, find, list, update, replace or delete.");
                        }
                        parser.advance();
                        if (operations.putIfAbsent(operation, action) != null) {
                            throw new SourceError(action, "JGL210", "This operation already has an access rule.");
                        }
                        accessRules.put(operation, access);
                    } while (parser.take(","));
                }
                parser.endLine();
            }
            parser.close();
        } else if (parser.current().text().equals("allow")) {
            throw new SourceError(parser.current(), "JGL210",
                    "Declare persistent operations inside an 'access' block using 'has ...', 'public has ...', or 'role \"NAME\" has ...'.");
        }
        return new Rules(
                java.util.Collections.unmodifiableMap(operations),
                java.util.Collections.unmodifiableMap(accessRules)
        );
    }

    /**
     * Parses an optional endpoint {@code allow} directive.
     *
     * <p>When omitted, endpoints default to {@code "authenticated"}. Explicitly writing
     * {@code allow authenticated} is rejected with {@code JGL104} to encourage clean defaults.</p>
     *
     * @return {@code "public"}, {@code "authenticated"}, or {@code "role:<name>"}
     * @throws SourceError with {@code JGL104} on {@code allow authenticated} or malformed role rules
     */
    String parseEndpointAllow() {
        String access = "authenticated";
        if (parser.take("allow")) {
            access = parseAllowRule();
            parser.endLine();
        }
        return access;
    }

    /**
     * Parses the rule following {@code allow}: either {@code public} or {@code role "NAME"}.
     * Rejects explicit {@code authenticated} because authentication is the default.
     *
     * @return normalized policy string ({@code "public"} or {@code "role:<name>"})
     * @throws SourceError with {@code JGL104} if the rule is missing, deprecated, or malformed
     */
    private String parseAllowRule() {
        if (parser.take("public")) return "public";
        if (parser.current().kind() == Kind.NAME && parser.current().text().equals("authenticated")) {
            throw new SourceError(parser.current(), "JGL104",
                    "Authentication is now the default; remove 'allow authenticated', or use 'allow public' or 'allow role \"NAME\"'.");
        }
        if (parser.current().kind() == Kind.NAME && parser.current().text().equals("role")) {
            return parseRoleRule();
        }
        throw new SourceError(parser.current(), "JGL104", "Expected 'public' or 'role \"NAME\"' after 'allow'.");
    }

    /**
     * Parses a {@code role "NAME"} rule, normalizing the role name to trimmed lowercase.
     *
     * @return normalized {@code "role:<name>"} policy string
     * @throws SourceError with {@code JGL104} if the role name is not a non-empty quoted string
     */
    private String parseRoleRule() {
        parser.advance();
        Token roleToken = parser.current();
        if (roleToken.kind() != Kind.STRING) {
            throw new SourceError(roleToken, "JGL104", "Expected a quoted role name after 'role'.");
        }
        String role = parser.string().strip().toLowerCase(Locale.ROOT);
        if (role.isEmpty()) {
            throw new SourceError(roleToken, "JGL104", "Role name must not be empty.");
        }
        return "role:" + role;
    }
}
