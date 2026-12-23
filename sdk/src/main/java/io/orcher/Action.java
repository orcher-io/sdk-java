package io.orcher;

/** A step or a branch of a workflow that has no result. */
@FunctionalInterface
public interface Action {
    void run() throws Exception;
}
