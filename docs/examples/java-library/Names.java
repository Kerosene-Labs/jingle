package example;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeoutException;

public final class Names {
    private Names() {}

    public static List<String> uppercase(List<String> names) {
        return names.stream().map(name -> name.toUpperCase(Locale.ROOT)).toList();
    }

    public static String lookup(String name) throws TimeoutException {
        if (name.equals("slow")) throw new TimeoutException();
        return name;
    }
}
