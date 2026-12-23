package io.orcher;

import java.util.List;
import java.util.Optional;

/** Reads an actor's state, which the engine keeps. */
public interface ReadState {
    /** The value kept under {@code key}, if there is one. */
    <T> Optional<T> get(String key, Class<T> type);

    /** {@link #get(String, Class)} for a type with arguments. */
    <T> Optional<T> get(String key, TypeOf<T> type);

    /** Whether there is a value under {@code key}. */
    boolean exists(String key);

    /** Every key. */
    default List<String> list() {
        return list("");
    }

    /** The keys that start with {@code prefix}. */
    List<String> list(String prefix);
}
