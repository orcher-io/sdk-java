package io.orcher;

/**
 * Writes to one stream.
 *
 * <pre>{@code
 * for (String token : tokens) {
 *     ctx.stream("tokens").write(token);
 * }
 * }</pre>
 */
public interface StreamWriter {
    /** The stream's name. */
    String name();

    /**
     * Appends a value, and returns its offset in the stream. The stream is created by its first
     * value. Each call is stored once: the worker sends a write that did not get through again.
     */
    long write(Object value);
}
