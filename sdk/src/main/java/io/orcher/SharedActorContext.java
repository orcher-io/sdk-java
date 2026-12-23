package io.orcher;

/**
 * What a shared operation learns about its actor, whose state it can only read.
 *
 * <p>The operation's thread is interrupted when the worker is stopping and its grace time is over.
 * The SDK implements this interface; a later version may add methods.
 */
public interface SharedActorContext {
    /** The name the actor is defined under. */
    String actorName();

    /** Which of the actors of its kind this one is. */
    String key();

    /** The name of the operation that runs. */
    String operationName();

    /** The id of this run of the operation. */
    String executionId();

    /** The actor's state. */
    ReadState state();
}
