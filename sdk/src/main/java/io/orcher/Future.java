package io.orcher;

/**
 * The result of a branch started with {@link WorkflowContext#async}.
 *
 * @param <T> what the branch returns
 */
public interface Future<T> {
    /**
     * Waits for the branch to end, and returns what it did or throws what it threw. A checked
     * exception is thrown as the cause of an {@link OrcherException}.
     */
    T await();
}
