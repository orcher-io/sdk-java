package io.orcher;

import java.util.function.UnaryOperator;

/**
 * Reads and changes an actor's state, which the engine keeps. Each change is kept as it is made,
 * also when the operation then fails.
 */
public interface ActorState extends ReadState {
    /** Keeps a value under {@code key}. */
    void set(String key, Object value);

    /**
     * Changes the value under {@code key}, and returns the new one.
     *
     * @param initial what {@code change} is given when there is none
     */
    default <T> T update(String key, Class<T> type, T initial, UnaryOperator<T> change) {
        T value = change.apply(get(key, type).orElse(initial));
        set(key, value);
        return value;
    }

    /** {@link #update(String, Class, Object, UnaryOperator)} for a type with arguments. */
    default <T> T update(String key, TypeOf<T> type, T initial, UnaryOperator<T> change) {
        T value = change.apply(get(key, type).orElse(initial));
        set(key, value);
        return value;
    }

    /** Removes the value under {@code key}, and says whether there was one. */
    boolean delete(String key);

    /** Removes every value. */
    default void clearAll() {
        list().forEach(this::delete);
    }
}
