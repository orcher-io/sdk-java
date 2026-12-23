package io.orcher;

/**
 * Answers a query or an update from a workflow's own variables.
 *
 * @param <A> what it is asked with
 * @param <R> what it answers
 */
@FunctionalInterface
public interface Handler<A, R> {
    R handle(A args) throws Exception;
}
