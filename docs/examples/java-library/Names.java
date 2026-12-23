package example;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeoutException;

/**
 * Example Java helper library demonstrating static methods callable from Jingle code.
 *
 * <p>Provides pure transformation and fallible lookup helpers used by the Jingle documentation
 * examples.</p>
 */
public final class Names {
    /** Prevents instantiation of this static utility class. */
    private Names() {}

    /**
     * Converts each string in {@code names} to uppercase using {@link Locale#ROOT}.
     *
     * @param names non-null list of non-null input names
     * @return immutable list containing the uppercased names in the original order
     */
    public static List<String> uppercase(List<String> names) {
        return names.stream().map(name -> name.toUpperCase(Locale.ROOT)).toList();
    }

    /**
     * Looks up a name, simulating a timeout failure when given {@code "slow"}.
     *
     * @param name non-null name to look up
     * @return the supplied {@code name} unchanged when the lookup succeeds
     * @throws TimeoutException if {@code name} equals {@code "slow"}
     */
    public static String lookup(String name) throws TimeoutException {
        if (name.equals("slow")) throw new TimeoutException();
        return name;
    }
}
