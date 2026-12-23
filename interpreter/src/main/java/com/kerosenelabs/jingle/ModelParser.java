package com.kerosenelabs.jingle;

import com.kerosenelabs.jingle.Ast.Shape;
import com.kerosenelabs.jingle.Lexer.Kind;
import com.kerosenelabs.jingle.Lexer.Token;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Focused parser for {@code persistent [web] resource} field schemas and their {@code access} blocks.
 *
 * <p>Validates SQLite column-name uniqueness (case-insensitive), generated UUID primary keys,
 * inline {@code one of "..."} and named {@code choice} types, optional/required/unique modifiers,
 * foreign-key {@code references}, and typed default literals before delegating access rules to
 * {@link AccessParser}.</p>
 */
final class ModelParser {
    private final Parser parser;
    private final AccessParser accessParser;

    /**
     * Creates a model parser sharing the active {@link Parser} token cursor.
     *
     * @param parser       parent parser supplying token navigation and literal helpers
     * @param accessParser parser responsible for the trailing {@code access} block
     */
    ModelParser(Parser parser, AccessParser accessParser) {
        this.parser = parser;
        this.accessParser = accessParser;
    }

    /**
     * Parses all {@code has ...} field declarations and the optional {@code access} block for a
     * persistent resource.
     *
     * @param resourceName declaration token naming the persistent resource
     * @param web          {@code true} when marked {@code web resource}
     * @param shapes       project-wide {@code type} and {@code choice} declarations available for lookup
     * @param section      optional nested folder section prefix (for example, {@code "sales"})
     * @return immutable {@link Persistence.Declaration} describing the schema and exposed operations
     * @throws SourceError with {@code JGL210} on invalid field definitions, defaults, or access rules
     */
    Persistence.Declaration parse(Token resourceName, boolean web, Map<String, Shape> shapes, String section) {
        var columns = new LinkedHashMap<String, Persistence.Field>();
        var sqlNames = new HashSet<String>();
        while (parser.take("has")) {
            Token name = parser.newName(Map.of());
            if (!sqlNames.add(name.text().toLowerCase(Locale.ROOT))) {
                throw new SourceError(name, "JGL210", "SQLite column names must be unique ignoring case.");
            }
            parser.expect("as");
            Token typeAt = parser.current();
            Storage.Type type;
            List<String> choices = List.of();
            if (parser.take("one")) {
                parser.expect("of");
                choices = parseInlineChoices(typeAt);
                type = Storage.Type.TEXT;
            } else {
                Shape namedChoice = shapes.get(typeAt.text());
                if (namedChoice != null && namedChoice.isChoice()) {
                    type = Storage.Type.TEXT;
                    choices = namedChoice.choices();
                } else {
                    type = parseColumnType(typeAt);
                }
                parser.advance();
            }
            if (name.text().equals("id")) {
                if (type != Storage.Type.UUID) throw new SourceError(typeAt, "JGL210", "The generated id is a UUID.");
                parser.expect("automatically");
                parser.expect("generated");
                parser.endLine();
                continue;
            }
            if (name.text().equalsIgnoreCase("id")) {
                throw new SourceError(name, "JGL210", "Use lowercase id for the generated primary key.");
            }
            boolean optional = parser.take("optional");
            if (!optional) parser.take("required");
            boolean unique = parser.take("unique");
            Token reference = null;
            if (parser.take("references")) {
                if (type != Storage.Type.UUID) throw new SourceError(typeAt, "JGL210", "A reference field must be a UUID.");
                reference = parser.newName(Map.of());
            }
            Object defaultValue = parser.take("default") ? parseDefaultValue(type, typeAt) : null;
            if (columns.size() == 32) {
                throw new SourceError(name, "JGL210", "A persistent resource can have up to 32 stored fields plus id.");
            }
            if (defaultValue instanceof String text && !choices.isEmpty() && !choices.contains(text)) {
                throw new SourceError(name, "JGL210", "Default value '" + text + "' must be one of the declared choices.");
            }
            if (defaultValue instanceof String text && (text.length() > Persistence.MAX_TEXT_FIELD
                    || (!optional && text.isBlank()))) {
                throw new SourceError(name, "JGL210", "Use a valid Text value as the default.");
            }
            columns.put(name.text(), new Persistence.Field(name, typeAt, reference,
                    new Storage.Column(name.text(), type, optional, unique, defaultValue,
                            reference == null ? null : reference.text(), choices)));
            parser.endLine();
        }
        var rules = accessParser.parseAccessBlock();
        return new Persistence.Declaration(resourceName, web, List.copyOf(columns.values()),
                rules.operations(), rules.accessRules(), section);
    }

    /**
     * Parses a comma-separated inline {@code one of "..."} choice list, rejecting blank, overlong, or duplicate values.
     *
     * @param typeAt leading {@code one} token used for empty-list diagnostics
     * @return immutable list of choice strings in declaration order
     * @throws SourceError with {@code JGL210} if any choice value is invalid or duplicated
     */
    private List<String> parseInlineChoices(Token typeAt) {
        var values = new ArrayList<String>();
        var seen = new LinkedHashSet<String>();
        while (true) {
            Token optionToken = parser.current();
            String option = parser.string();
            if (option.isBlank()) {
                throw new SourceError(optionToken, "JGL210", "Choice values cannot be blank.");
            }
            if (option.length() > Persistence.MAX_TEXT_FIELD) {
                throw new SourceError(optionToken, "JGL210", "Choice values are too long.");
            }
            if (!seen.add(option)) {
                throw new SourceError(optionToken, "JGL210", "Duplicate choice value '" + option + "'.");
            }
            values.add(option);
            if (!parser.take(",")) break;
        }
        if (values.isEmpty()) {
            throw new SourceError(typeAt, "JGL210", "Declare at least one choice value.");
        }
        return List.copyOf(values);
    }

    /**
     * Maps a persistent column type keyword token to its {@link Storage.Type}.
     *
     * @param typeAt type name token
     * @return corresponding storage column type
     * @throws SourceError with {@code JGL210} if the token is not a supported stored field type
     */
    private static Storage.Type parseColumnType(Token typeAt) {
        return switch (typeAt.text()) {
            case "Text" -> Storage.Type.TEXT;
            case "Number" -> Storage.Type.INTEGER;
            case "Boolean" -> Storage.Type.BOOLEAN;
            case "UUID" -> Storage.Type.UUID;
            case "Email" -> Storage.Type.EMAIL;
            case "URL" -> Storage.Type.URL;
            case "Timestamp" -> Storage.Type.TIMESTAMP;
            case "Decimal" -> Storage.Type.DECIMAL;
            default -> throw new SourceError(typeAt, "JGL210",
                    "Use Text, Number, Boolean, UUID, Email, URL, Timestamp, Decimal, a choice type, or one of \"...\" for a stored field.");
        };
    }

    /**
     * Parses and validates a literal {@code default} value for a persistent column.
     *
     * @param type   resolved storage column type
     * @param typeAt type token used in validation error messages
     * @return normalized default value ({@code String}, {@code Long}, or {@code Boolean})
     * @throws SourceError with {@code JGL210} if the default is invalid for {@code type} or is a UUID
     */
    private Object parseDefaultValue(Storage.Type type, Token typeAt) {
        Token value = parser.current();
        return switch (type) {
            case TEXT -> parser.string();
            case EMAIL, URL, TIMESTAMP, DECIMAL -> {
                String raw = parser.string();
                String valid = Validation.validate(type, raw);
                if (valid == null) {
                    throw new SourceError(value, "JGL210", "Default value is not a valid " + typeAt.text() + ".");
                }
                yield valid;
            }
            case INTEGER -> {
                try {
                    if (!parser.at(Kind.INTEGER)) throw new NumberFormatException();
                    parser.advance();
                    yield Long.parseLong(value.text());
                } catch (NumberFormatException invalid) {
                    throw new SourceError(value, "JGL210", "Use a signed 64-bit integer default.");
                }
            }
            case BOOLEAN -> {
                if (!parser.take("true") && !parser.take("false")) {
                    throw parser.syntax("Use true or false for a Boolean default.");
                }
                yield Boolean.valueOf(value.text());
            }
            case UUID -> throw new SourceError(value, "JGL210", "UUID fields cannot have defaults.");
        };
    }
}
