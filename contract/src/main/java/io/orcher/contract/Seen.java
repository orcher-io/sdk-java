package io.orcher.contract;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/** What the worker saw, by key, for what a client cannot see. */
final class Seen {
    private static final Map<String, List<Object>> VALUES = new ConcurrentHashMap<>();

    /** The input of what is observed by a key. */
    record Keyed(String key) {}

    private Seen() {}

    private static List<Object> of(String what, String key) {
        return VALUES.computeIfAbsent(what + " " + key, k -> new CopyOnWriteArrayList<>());
    }

    static void add(String what, String key, Object value) {
        of(what, key).add(value);
    }

    static List<Object> added(String what, String key) {
        return List.copyOf(of(what, key));
    }

    /** Counts one more, and returns how many that makes. */
    static int count(String what, String key) {
        var counted = of(what, key);
        synchronized (counted) {
            counted.add(true);
            return counted.size();
        }
    }

    static int counted(String what, String key) {
        return of(what, key).size();
    }

    /** A JSON object of names and values, which may be null. */
    static Map<String, Object> object(Object... entries) {
        var object = new LinkedHashMap<String, Object>();
        for (int i = 0; i < entries.length; i += 2) {
            object.put((String) entries[i], entries[i + 1]);
        }
        return object;
    }
}
