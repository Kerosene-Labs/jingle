package com.kerosenelabs.jingle;

import com.kerosenelabs.jingle.Ast.*;
import com.kerosenelabs.jingle.Lexer.Token;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A call site linked to the exact {@code public static} Java method declared by an {@code import java} statement.
 *
 * @param first      string token naming the Java target, used for diagnostics
 * @param type       declared Jingle return type
 * @param parameters declared Jingle parameter signatures
 * @param handle     resolved {@link MethodHandle} for invocation
 * @param failures   checked exception classes mapped to declared Jingle failure variant names
 */
record JavaBinding(Token first, Type type, List<Property> parameters, MethodHandle handle,
                   Map<Class<?>, String> failures) implements Expression {
    /**
     * Resolves and type-checks a {@code public static} Java method and its checked-exception failure mappings.
     *
     * @param site       declaration token used for error reporting
     * @param target     fully qualified {@code ClassName.methodName} target
     * @param parameters declared Jingle parameter signatures
     * @param result     declared Jingle return type
     * @param variants   failure variant names mapped to exception class names
     * @param loader     class loader used to resolve target classes and exceptions
     * @return linked {@link JavaBinding} ready for invocation
     * @throws SourceError with {@code JGL114} if the method, types, or exception mappings are invalid
     */
    static JavaBinding link(Token site, String target, List<Property> parameters, Type result,
                            Map<String, String> variants, ClassLoader loader) {
        int split = target.lastIndexOf('.');
        if (split <= 0 || split == target.length() - 1 || !target.matches("[A-Za-z0-9_$.]+")) {
            throw invalid(site, "Expected a fully qualified Java method name.");
        }
        var raw = parameters.stream().map(p -> raw(site, p.type())).toArray(Class<?>[]::new);
        raw(site, result);
        for (String exception : variants.values()) {
            if (!exception.matches("[A-Za-z0-9_$.]+")) {
                throw invalid(site, "Expected a Java exception class name.");
            }
        }
        try {
            Class<?> owner = Class.forName(target.substring(0, split), false, loader);
            String name = target.substring(split + 1);
            var candidates = Arrays.stream(owner.getDeclaredMethods())
                    .filter(m -> m.getName().equals(name) && Arrays.equals(m.getParameterTypes(), raw)).toList();
            if (candidates.size() != 1) throw invalid(site, "Expected exactly one matching Java method.");
            var method = candidates.getFirst();
            if (!Modifier.isPublic(owner.getModifiers()) || !Modifier.isPublic(method.getModifiers())
                    || !Modifier.isStatic(method.getModifiers()) || method.isBridge() || method.isSynthetic()
                    || method.getTypeParameters().length != 0 || !matches(result, method.getGenericReturnType())) {
                throw invalid(site, "Expected a public static method with the exact declared result type.");
            }
            var types = method.getGenericParameterTypes();
            for (int i = 0; i < types.length; i++) {
                if (!matches(parameters.get(i).type(), types[i])) {
                    throw invalid(parameters.get(i).name(), "Java parameter type does not match the declaration.");
                }
            }
            var failures = new LinkedHashMap<Class<?>, String>();
            for (var variant : variants.entrySet()) {
                Class<?> exception = Class.forName(variant.getValue(), false, loader);
                if (!Exception.class.isAssignableFrom(exception) || failures.put(exception, variant.getKey()) != null) {
                    throw invalid(site, "Each failure must map to a distinct Java exception class.");
                }
            }
            for (var exception : method.getExceptionTypes()) {
                if (!RuntimeException.class.isAssignableFrom(exception) && !Error.class.isAssignableFrom(exception)
                        && !failures.containsKey(exception)) {
                    throw invalid(site, "Missing mapping for checked exception " + exception.getName() + ".");
                }
            }
            var handle = MethodHandles.publicLookup().unreflect(method);
            return new JavaBinding(site, result, parameters, handle, java.util.Collections.unmodifiableMap(failures));
        } catch (ClassNotFoundException e) {
            throw invalid(site, "Java class " + e.getMessage() + " is not on the classpath. "
                    + "Run jingle install, or add your own library to JINGLE_JAVA_CLASSPATH.");
        } catch (ReflectiveOperationException | LinkageError | TypeNotPresentException
                 | java.lang.reflect.MalformedParameterizedTypeException | SecurityException e) {
            throw invalid(site, "Cannot resolve the exact public static Java signature on the host classpath.");
        }
    }

    /**
     * Creates a {@code JGL114} Java-binding diagnostic anchored at {@code site}.
     *
     * @param site    declaration token
     * @param message diagnostic message
     * @return constructed {@link SourceError}
     */
    private static SourceError invalid(Token site, String message) {
        return new SourceError(site, "JGL114", message);
    }

    /**
     * Maps a Jingle type to the raw Java {@link Class} expected in a {@code public static} method signature.
     *
     * @param site declaration token for diagnostics
     * @param type Jingle type to convert
     * @return corresponding raw Java class
     * @throws SourceError with {@code JGL114} for unsupported types (objects, {@code Result}, {@code Optional})
     */
    private static Class<?> raw(Token site, Type type) {
        return switch (type) {
            case Scalar scalar -> scalarClass(scalar, false);
            case ListType list -> {
                raw(site, list.element());
                yield List.class;
            }
            case ObjectType ignored -> throw invalid(site, "Java imports support scalars and lists only.");
            case ResultType ignored -> throw invalid(site, "Java imports support scalars and lists only.");
            case OptionalType ignored -> throw invalid(site, "Java imports support scalars and lists only.");
        };
    }

    /**
     * Maps a Jingle {@link Scalar} to its primitive or boxed Java class.
     *
     * @param scalar Jingle scalar type
     * @param boxed  {@code true} to return {@link Long}/{@link Boolean} for generic list arguments
     * @return Java class representing {@code scalar}
     */
    private static Class<?> scalarClass(Scalar scalar, boolean boxed) {
        return switch (scalar) {
            case TEXT, EMAIL, URL, TIMESTAMP, DECIMAL -> String.class;
            case INTEGER -> boxed ? Long.class : long.class;
            case BOOLEAN -> boxed ? Boolean.class : boolean.class;
        };
    }

    /**
     * Verifies that a reflected Java generic return or parameter type matches the declared Jingle type exactly.
     *
     * @param expected declared Jingle type
     * @param actual   reflected Java generic type
     * @return {@code true} if the types match
     */
    private static boolean matches(Type expected, java.lang.reflect.Type actual) {
        return switch (expected) {
            case Scalar scalar -> actual == scalarClass(scalar, false);
            case ListType list -> actual instanceof ParameterizedType generic && generic.getRawType() == List.class
                    && (list.element() instanceof Scalar scalar
                        ? generic.getActualTypeArguments()[0] == scalarClass(scalar, true)
                        : matches(list.element(), generic.getActualTypeArguments()[0]));
            case ObjectType ignored -> false;
            case ResultType ignored -> false;
            case OptionalType ignored -> false;
        };
    }

    /**
     * Runtime exception signaling either a mapped Java failure variant or an unmapped invocation failure.
     */
    static final class Failure extends RuntimeException {
        final String variant;

        /**
         * Creates a Java binding failure for a mapped variant name, or {@code null} for an unmapped error.
         *
         * @param variant declared failure variant name, or {@code null}
         */
        Failure(String variant) {
            super(null, null, false, false);
            this.variant = variant;
        }
    }

    /**
     * Re-throws fatal JVM errors and preserves thread interruption status for {@link InterruptedException}.
     *
     * @param thrown throwable caught from reflection or method-handle invocation
     */
    @SuppressWarnings("removal")
    static void propagateFatal(Throwable thrown) {
        if (thrown instanceof VirtualMachineError fatal) throw fatal;
        if (thrown instanceof ThreadDeath fatal) throw fatal;
        if (thrown instanceof InterruptedException) Thread.currentThread().interrupt();
    }

    /**
     * Invokes the linked Java method handle with named Jingle argument values.
     *
     * @param arguments bound argument map keyed by parameter name
     * @return raw Java return value
     * @throws Failure if the Java call throws any non-fatal exception
     */
    Object invoke(Map<String, Object> arguments) {
        Object[] values = new Object[parameters.size()];
        for (int i = 0; i < values.length; i++) values[i] = arguments.get(parameters.get(i).name().text());
        try {
            return handle.invokeWithArguments(values);
        } catch (Throwable thrown) {
            propagateFatal(thrown);
            throw new Failure(failures.get(thrown.getClass()));
        }
    }
}
